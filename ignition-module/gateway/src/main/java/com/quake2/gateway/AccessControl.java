/*
 * Copyright (C) 2026 Mike Dillmann (DivCurl)
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.quake2.gateway;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Deque;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Master password, optional play password, and the settings they protect (as ignition-quake's).
 * <ul>
 *   <li><b>Master password</b>: set on the first visit; unlocks Admin Settings. Stored as a
 *       salted PBKDF2 hash, never in plain text.</li>
 *   <li><b>Setup code</b>: random, new at every module start and printed to the gateway log. It
 *       is needed to set the master password the first time and to reset a forgotten one, so
 *       only someone who can read the gateway log can take charge. Replaced after each use.</li>
 *   <li><b>Play password</b>: optional (off by default), a shared code players enter before
 *       starting a game. Stored in plain text so the admin can see and share it.</li>
 * </ul>
 * Everything is kept in {@code user-lib/quake2-settings.properties}, so it survives gateway
 * restarts and module upgrades. If that file can't be written, settings still apply until the
 * next restart and {@link #isPersistent()} is false.
 */
final class AccessControl {

    private static final Logger logger = LoggerFactory.getLogger("Quake2.Access");

    /** Generated codes leave out 0/O and 1/I/L, so they are easy to read aloud. */
    private static final char[] CODE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789".toCharArray();

    static final int MIN_MASTER_LENGTH = 8;
    static final int MIN_PLAY_LENGTH = 6;
    static final int MAX_PASSWORD_LENGTH = 128;

    private static final int PBKDF2_ITERATIONS = 600_000;   // OWASP guidance for PBKDF2-HMAC-SHA256
    private static final long ADMIN_SESSION_MS = 12L * 60 * 60 * 1000;
    private static final int MAX_ADMIN_SESSIONS = 32;
    private static final long PLAY_PASS_MS = 30L * 24 * 60 * 60 * 1000;
    private static final int MAX_FAILURES = 5;
    private static final long FAILURE_WINDOW_MS = 5L * 60 * 1000;

    /** Settings the admin can change, with their defaults. */
    static final class Settings {
        int maxGames = Quake2Module.MAX_GAMES;
        int idleMinutes = Quake2Module.IDLE_SECONDS / 60;
        /** Room for all players' folders (saves, settings), in MB: past it, new players are refused */
        int playerStorageMB = 2048;
        /** Signed-in players' saves are deleted this many days after their last game; 0: never */
        int savesKeptDays = 7;
    }

    static final int MAX_SAVES_KEPT_DAYS = 365;

    static final int MIN_STORAGE_MB = 100, MAX_STORAGE_MB = 1_000_000;

    private final SecureRandom rng = new SecureRandom();
    private final File file;
    private volatile String setupCode;
    private volatile String masterHash, masterSalt;
    private volatile int masterIterations = PBKDF2_ITERATIONS;
    private volatile boolean playRequired;
    private volatile String playPassword;
    /** Changes whenever the play password changes, so earlier play passes stop working. */
    /** Play passes: the epoch they belong to (a new play password starts a new one) and the key
     *  they are signed with, both kept in the settings file, so passes outlive a restart */
    private volatile String playEpoch;
    /** {@link #masterGeneration} */
    private volatile int masterGeneration;
    private volatile byte[] passKey;
    /** The key players' ids are derived with (Players), kept in the settings file */
    private volatile byte[] playerKey;
    private volatile Settings settings = new Settings();
    private volatile boolean persistent = true;

    private final Map<String, Long> adminSessions = new ConcurrentHashMap<>();   // token -> expiry
    private final Map<String, Deque<Long>> failures = new ConcurrentHashMap<>(); // remote address -> times
    private static final int MAX_TRACKED_ADDRESSES = 1000;
    /** Password hashes (600,000 PBKDF2 iterations each) running at once: two at most */
    private final java.util.concurrent.Semaphore hashing = new java.util.concurrent.Semaphore(2);

    AccessControl(File file) {
        this.file = file;
        if (load()) {
            save();   // a settings file from before signed play passes or players: keep the keys from now on
        }
        rotateSetupCode();
    }

    private void rotateSetupCode() {
        setupCode = generateCode(12);
        logger.info("Quake II: setup code for the master password (first visit, or a forgotten password): {}",
                formatCode(setupCode));
    }

    // ── Master password ──────────────────────────────────────────────────────

    boolean isSetUp() {
        return masterHash != null;
    }

    /** Sets the master password with the setup code from the gateway log; null on success, else why not. */
    synchronized String setMasterWithSetupCode(String code, String password) {
        if (!equalsCode(code, setupCode)) {
            return "The setup code is not right. It is in the gateway log (search for \"setup code\").";
        }
        String bad = checkLength(password, MIN_MASTER_LENGTH, "The master password");
        if (bad != null) {
            return bad;
        }
        storeMaster(password);
        rotateSetupCode();
        adminSessions.clear();
        return save();
    }

    synchronized String changeMaster(String current, String password) {
        if (!verifyMaster(current)) {
            return "The current master password is not right.";
        }
        String bad = checkLength(password, MIN_MASTER_LENGTH, "The new master password");
        if (bad != null) {
            return bad;
        }
        storeMaster(password);
        adminSessions.clear();   // other logins end with the old password (the caller gets a new session)
        return save();
    }

    private void storeMaster(String password) {
        byte[] salt = new byte[16];
        rng.nextBytes(salt);
        // Hashed first: a login checked during the half second this takes (verifyMaster isn't
        // synchronized) sees the old salt with the old hash, not the new salt with it
        String hash = Base64.getEncoder().encodeToString(pbkdf2(password, salt, PBKDF2_ITERATIONS));
        masterSalt = Base64.getEncoder().encodeToString(salt);
        masterIterations = PBKDF2_ITERATIONS;
        masterHash = hash;
        masterGeneration++;
    }

    boolean verifyMaster(String password) {
        if (masterHash == null || password == null) {
            return false;
        }
        byte[] expected = Base64.getDecoder().decode(masterHash);
        byte[] actual = pbkdf2(password, Base64.getDecoder().decode(masterSalt), masterIterations);
        return MessageDigest.isEqual(expected, actual);
    }

    static byte[] pbkdf2(String password, byte[] salt, int iterations) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, 256);
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (Exception e) {
            throw new IllegalStateException("PBKDF2 not available", e);
        }
    }

    // ── Admin sessions ───────────────────────────────────────────────────────

    /** A new admin session: for the caller that just set or changed the master password. */
    synchronized String createAdminSession() {
        return newAdminSession();
    }

    /**
     * A new admin session for a login checked against the master password of {@code generation}
     * ({@link #masterGeneration}, read before the check); null if the password changed meanwhile, so
     * a login with the old one still being checked when it changed doesn't outlive the change.
     */
    synchronized String createAdminSession(int generation) {
        return generation == masterGeneration ? newAdminSession() : null;
    }

    /** Bumped each time the master password is set: the logins checked before it are refused. */
    int masterGeneration() {
        return masterGeneration;
    }

    private String newAdminSession() {
        long now = System.currentTimeMillis();
        adminSessions.values().removeIf(exp -> exp < now);
        while (adminSessions.size() >= MAX_ADMIN_SESSIONS) {   // drop the oldest
            adminSessions.entrySet().stream().min(Map.Entry.comparingByValue())
                    .ifPresent(e -> adminSessions.remove(e.getKey()));
        }
        String token = randomHex(32);
        adminSessions.put(token, now + ADMIN_SESSION_MS);
        return token;
    }

    boolean isAdmin(String token) {
        Long exp = token == null ? null : adminSessions.get(token);
        return exp != null && exp > System.currentTimeMillis();
    }

    void endAdminSession(String token) {
        if (token != null) {
            adminSessions.remove(token);
        }
    }

    static long adminSessionSeconds() {
        return ADMIN_SESSION_MS / 1000;
    }

    // ── Play password ────────────────────────────────────────────────────────

    boolean isPlayRequired() {
        return playRequired;
    }

    String getPlayPassword() {
        return playPassword;
    }

    /** Turns the play password on or off; a new password ends earlier play passes. */
    synchronized String updatePlay(boolean required, String password) {
        String pw = blankToNull(password);
        if (required) {
            String bad = checkPlay(pw);
            if (bad != null) {
                return bad;
            }
        }
        if (pw != null && !pw.equals(playPassword)) {
            playEpoch = randomHex(8);   // earlier passes no longer match
        }
        playRequired = required;
        playPassword = pw;
        return save();
    }

    /** Null if {@code pw} will do as the play password, else why not. It is compared ignoring case,
     *  spaces and dashes, so those don't count toward its length. */
    static String checkPlay(String pw) {
        if (pw == null || normalize(pw).length() < MIN_PLAY_LENGTH) {
            return "The play password must be at least " + MIN_PLAY_LENGTH
                    + " letters or digits (spaces and dashes don't count).";
        }
        return pw.length() > MAX_PASSWORD_LENGTH ? "The play password is too long." : null;
    }

    boolean verifyPlayPassword(String password) {
        return playPassword != null && password != null && equalsCode(password, playPassword);
    }

    /**
     * A play pass if {@code password} is the play password, else null: checked and issued under the
     * lock {@link #updatePlay} takes, so a pass is never signed for a new password's epoch after a
     * check against the old one (a plain comparison: no hashing held under the lock).
     */
    synchronized String playPassFor(String password) {
        return verifyPlayPassword(password) ? issuePlayPass() : null;
    }

    /**
     * A pass the browser keeps (cookie) after entering the play password: EPOCH.EXPIRY.SIGNATURE,
     * signed with the key in the settings file, so the gateway keeps no list and a restart keeps it.
     */
    String issuePlayPass() {
        String body = playEpoch + "." + (System.currentTimeMillis() + PLAY_PASS_MS);
        return body + "." + sign(body);
    }

    private String sign(String body) {
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(passKey, "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(mac.doFinal(body.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("HmacSHA256 not available", e);
        }
    }

    static long playPassSeconds() {
        return PLAY_PASS_MS / 1000;
    }

    /** True when no play password is required, or the pass is current. */
    boolean playAllowed(String token) {
        if (!playRequired) {
            return true;
        }
        if (token == null || token.length() > 200) {
            return false;
        }
        String[] part = token.split("\\.");
        if (part.length != 3 || !part[0].equals(playEpoch)) {
            return false;
        }
        try {
            if (Long.parseLong(part[1]) <= System.currentTimeMillis()) {
                return false;
            }
        } catch (NumberFormatException e) {
            return false;
        }
        byte[] want = sign(part[0] + "." + part[1]).getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        return MessageDigest.isEqual(want, part[2].getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    }

    String generatePlayPassword() {
        return formatCode(generateCode(12));
    }

    // ── Admin settings ───────────────────────────────────────────────────────

    Settings getSettings() {
        return settings;
    }

    /** Null if the settings are in range, else why not. */
    static String checkSettings(Settings s) {
        if (s.maxGames < 1 || s.maxGames > 64) {
            return "Max games must be between 1 and 64.";
        }
        if (s.idleMinutes < 1 || s.idleMinutes > 240) {
            return "The idle timeout must be between 1 and 240 minutes.";
        }
        if (s.playerStorageMB < MIN_STORAGE_MB || s.playerStorageMB > MAX_STORAGE_MB) {
            return "Player storage must be between " + MIN_STORAGE_MB + " and " + MAX_STORAGE_MB + " MB.";
        }
        if (s.savesKeptDays < 0 || s.savesKeptDays > MAX_SAVES_KEPT_DAYS) {
            return "Saves are kept 1 to " + MAX_SAVES_KEPT_DAYS + " days, or forever.";
        }
        return null;
    }

    synchronized String updateSettings(Settings s) {
        String bad = checkSettings(s);
        if (bad != null) {
            return bad;
        }
        settings = s;
        return save();
    }

    // ── Failed attempts (per remote address) ─────────────────────────────────

    /**
     * Counts an attempt from {@code addr} before its password is checked, so a burst of requests
     * can't all pass the lockout first; false while it is locked out. A success clears the count
     * ({@link #clearFailures}); an attempt refused for another reason is taken back
     * ({@link #undoAttempt}).
     */
    boolean beginAttempt(String addr) {
        if (failures.size() > MAX_TRACKED_ADDRESSES) {
            failures.entrySet().removeIf(e -> {
                Deque<Long> d = e.getValue();
                synchronized (d) {
                    prune(d);
                    return d.isEmpty();
                }
            });
        }
        Deque<Long> d = failures.computeIfAbsent(addr, k -> new ArrayDeque<>());
        synchronized (d) {
            prune(d);
            if (d.size() >= MAX_FAILURES) {
                return false;
            }
            d.addLast(System.currentTimeMillis());
            return true;
        }
    }

    void undoAttempt(String addr) {
        Deque<Long> d = failures.get(addr);
        if (d != null) {
            synchronized (d) {
                d.pollLast();
            }
        }
    }

    /** Takes one of the two password hashes allowed at once; false: busy (the caller says 429). */
    boolean tryHashing() {
        return hashing.tryAcquire();
    }

    void doneHashing() {
        hashing.release();
    }

    void clearFailures(String addr) {
        failures.remove(addr);
    }

    /** True while {@code addr} is locked out; counts nothing. */
    boolean isLockedOut(String addr) {
        Deque<Long> d = failures.get(addr);
        if (d == null) {
            return false;
        }
        synchronized (d) {
            prune(d);
            return d.size() >= MAX_FAILURES;
        }
    }

    private static void prune(Deque<Long> d) {
        long cutoff = System.currentTimeMillis() - FAILURE_WINDOW_MS;
        while (!d.isEmpty() && d.peekFirst() < cutoff) {
            d.removeFirst();
        }
    }

    // ── Storage ──────────────────────────────────────────────────────────────

    boolean isPersistent() {
        return persistent;
    }

    /** The key players' ids are derived with. */
    byte[] playerKey() {
        return playerKey.clone();
    }

    /** Reads the settings file; true if it lacked the play passes' or players' keys (now made). */
    private boolean load() {
        playEpoch = randomHex(8);
        passKey = new byte[32];
        rng.nextBytes(passKey);
        playerKey = new byte[32];
        rng.nextBytes(playerKey);
        if (!file.isFile()) {
            return true;   // the keys are kept from the start
        }
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(file.toPath())) {
            p.load(in);
        } catch (IOException | IllegalArgumentException e) {
            // Unreadable: the next save would replace it, and with it the master password and the
            // players' key (every signed-in player's way back). Kept aside first
            logger.error("Quake II: could not read {}: {}. Starting with new settings; the old file is kept as {}",
                    file, e.getMessage(), keepAside());
            return false;
        }
        boolean made = true;
        String epoch = blankToNull(p.getProperty("play.epoch"));
        String key = blankToNull(p.getProperty("play.passKey"));
        if (epoch != null && epoch.matches("[0-9a-f]{16}") && key != null) {
            try {
                byte[] k = Base64.getDecoder().decode(key);
                if (k.length == 32) {
                    playEpoch = epoch;
                    passKey = k;
                    made = false;
                }
            } catch (IllegalArgumentException e) {
                // a damaged key: a new one (players enter the play password again)
            }
        }
        String pk = blankToNull(p.getProperty("players.key"));
        boolean playerKeyKept = false;
        if (pk != null) {
            try {
                byte[] k = Base64.getDecoder().decode(pk);
                if (k.length == 32) {
                    playerKey = k;
                    playerKeyKept = true;
                }
            } catch (IllegalArgumentException e) {
                // a damaged key: a new one (signed-in players can't be found again)
            }
        }
        if (!playerKeyKept) {
            made = true;
            if (pk != null) {
                logger.error("Quake II: the players' key in {} is damaged; signed-in players start over. "
                        + "The old file is kept as {}", file, keepAside());
            }
        }
        masterHash = blankToNull(p.getProperty("master.hash"));
        masterSalt = blankToNull(p.getProperty("master.salt"));
        masterIterations = Math.max(1, parseInt(p.getProperty("master.iterations"), PBKDF2_ITERATIONS));
        if (masterHash == null || masterSalt == null) {
            masterHash = null;
            masterSalt = null;
        }
        playRequired = Boolean.parseBoolean(p.getProperty("play.required", "false"));
        playPassword = blankToNull(p.getProperty("play.password"));
        if (playRequired && playPassword == null) {
            playRequired = false;
        }
        Settings s = new Settings();
        s.maxGames = Math.max(1, Math.min(64, parseInt(p.getProperty("games.max"), s.maxGames)));
        s.idleMinutes = Math.max(1, Math.min(240, parseInt(p.getProperty("games.idleMinutes"), s.idleMinutes)));
        s.playerStorageMB = Math.max(MIN_STORAGE_MB, Math.min(MAX_STORAGE_MB,
                parseInt(p.getProperty("players.storageMB"), s.playerStorageMB)));
        s.savesKeptDays = Math.max(0, Math.min(MAX_SAVES_KEPT_DAYS,
                parseInt(p.getProperty("players.savesKeptDays"), s.savesKeptDays)));
        settings = s;
        return made;
    }

    /** A copy of the settings file beside it (before it is replaced), by name; "(none)" if it can't be made. */
    private String keepAside() {
        Path copy = file.toPath().resolveSibling(file.getName() + ".bad-" + System.currentTimeMillis());
        try {
            Files.copy(file.toPath(), copy);
            restrictToOwner(copy);
            return copy.getFileName().toString();
        } catch (IOException e) {
            return "(none: " + e.getMessage() + ")";
        }
    }

    /** Writes the settings file; null on success, else a warning (settings still apply until restart). */
    private String save() {
        Properties p = new Properties();
        if (masterHash != null) {
            p.setProperty("master.hash", masterHash);
            p.setProperty("master.salt", masterSalt);
            p.setProperty("master.iterations", Integer.toString(masterIterations));
        }
        p.setProperty("play.required", Boolean.toString(playRequired));
        p.setProperty("play.epoch", playEpoch);
        p.setProperty("play.passKey", Base64.getEncoder().encodeToString(passKey));
        if (playPassword != null) {
            p.setProperty("play.password", playPassword);
        }
        Settings s = settings;
        p.setProperty("games.max", Integer.toString(s.maxGames));
        p.setProperty("games.idleMinutes", Integer.toString(s.idleMinutes));
        p.setProperty("players.storageMB", Integer.toString(s.playerStorageMB));
        p.setProperty("players.savesKeptDays", Integer.toString(s.savesKeptDays));
        p.setProperty("players.key", Base64.getEncoder().encodeToString(playerKey));
        try {
            Path target = file.toPath();
            Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
            try (OutputStream out = Files.newOutputStream(tmp)) {
                p.store(out, "Ignition Quake II settings (master password is a salted hash)");
            }
            restrictToOwner(tmp);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            persistent = true;
            return null;
        } catch (IOException e) {
            persistent = false;
            logger.warn("Quake II: could not save {}: {}", file, e.getMessage());
            return "Saved for now, but could not write " + file.getName() + ": the change will be lost at the next restart.";
        }
    }

    /** A message from a save that only warns (the change applied). */
    static boolean isSaveWarning(String msg) {
        return msg != null && msg.startsWith("Saved for now");
    }

    private static void restrictToOwner(Path f) {
        try {
            Files.setPosixFilePermissions(f, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException | IOException e) {
            // not a POSIX filesystem (Windows): rely on the folder's permissions
        }
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private String generateCode(int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(CODE_ALPHABET[rng.nextInt(CODE_ALPHABET.length)]);
        }
        return sb.toString();
    }

    /** "ABCDEFGHJKMN" as "ABCD-EFGH-JKMN". */
    private static String formatCode(String code) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < code.length(); i++) {
            if (i > 0 && i % 4 == 0) {
                sb.append('-');
            }
            sb.append(code.charAt(i));
        }
        return sb.toString();
    }

    /** Codes compare ignoring case, spaces and dashes, in constant time. */
    private static boolean equalsCode(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        return MessageDigest.isEqual(normalize(a).getBytes(java.nio.charset.StandardCharsets.UTF_8),
                normalize(b).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static String normalize(String s) {
        return s.replaceAll("[\\s-]", "").toUpperCase(java.util.Locale.ROOT);
    }

    private static String checkLength(String pw, int min, String what) {
        if (pw == null || pw.length() < min) {
            return what + " must be at least " + min + " characters.";
        }
        if (pw.length() > MAX_PASSWORD_LENGTH) {
            return what + " is too long.";
        }
        return null;
    }

    private String randomHex(int bytes) {
        byte[] b = new byte[bytes];
        rng.nextBytes(b);
        StringBuilder sb = new StringBuilder(bytes * 2);
        for (byte x : b) {
            sb.append(String.format("%02x", x));
        }
        return sb.toString();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static int parseInt(String s, int dflt) {
        try {
            return s == null ? dflt : Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return dflt;
        }
    }
}
