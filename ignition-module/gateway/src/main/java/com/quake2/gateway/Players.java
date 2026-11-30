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

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Signed-in players: a name and a password, kept on the gateway as nothing but a folder. The
 * player's id is derived from both (a slow salted hash: PBKDF2 with a key of the gateway's own),
 * so the same name and password find the same player from any browser and the password is never
 * stored; the id is the browser's sign-in (cookie), and the folder, user-lib/quake2-players/FOLDER/,
 * is named by a hash of the id, so a folder's name (in a listing, a backup or the log) doesn't
 * sign anyone in. Two players may share a name: with different passwords they are
 * different players. Each folder holds the player's saves ({@code GAME/save/SLOT/}) and
 * {@value #INFO}: the name as first typed, and when the player was created and last played.
 * <p>
 * A player who hasn't played for the admin's number of days loses their saves (the folder and the
 * sign-in stay): {@link #sweep}, every hour. Anonymous players have no folder here: their games
 * run in a folder of the game's own, deleted when it ends (GameServer).
 */
final class Players {

    private static final Logger logger = LoggerFactory.getLogger("Quake2.Players");

    /** The browser's sign-in: the player's id */
    static final String COOKIE = "q2player";
    static final Pattern ID = Pattern.compile("[a-f0-9]{32}");
    static final Pattern NAME = Pattern.compile("[A-Za-z0-9 _.-]{1,15}");
    static final int MIN_PASSWORD = 6;
    static final String INFO = "player.properties";
    private static final int ITERATIONS = 600_000;   // as the master password's
    private static final long DAY_MS = 24L * 60 * 60 * 1000;

    /** A player's folder and what {@value #INFO} says. */
    static final class Info {
        /** The sign-in id; null for a folder read without it (the sweep) */
        final String id;
        final String folder;
        final Path dir;
        String name;
        long created, lastPlayed;
        /** When the saves were last deleted for want of play, and after how many days; 0: never */
        long savesDeleted;
        int savesDeletedDays;

        Info(String id, String folder, Path dir) {
            this.id = id;
            this.folder = folder;
            this.dir = dir;
        }
    }

    private final Path root;
    private final byte[] key;

    /** @param key the gateway's own (AccessControl), so ids can't be worked out elsewhere */
    Players(Path root, byte[] key) {
        this.root = root;
        this.key = key.clone();
    }

    Path root() {
        return root;
    }

    /** Null if the name will do, else why not. */
    static String checkName(String name) {
        return name == null || name.trim().isEmpty() || !NAME.matcher(name.trim()).matches()
                ? "A name is 1 to 15 letters, digits, spaces, dots, dashes or underscores." : null;
    }

    /** Null if the password will do, else why not. */
    static String checkPassword(String pw) {
        if (pw == null || pw.length() < MIN_PASSWORD) {
            return "The password must be at least " + MIN_PASSWORD + " characters.";
        }
        return pw.length() > AccessControl.MAX_PASSWORD_LENGTH ? "The password is too long." : null;
    }

    /**
     * The player's id: PBKDF2 of the password, salted with the gateway's key and the name (case
     * and repeated spaces ignored), 32 hex digits. Slow on purpose (about half a second): the
     * caller holds one of AccessControl's hashing permits.
     */
    String id(String name, String password) {
        String n = name.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        byte[] nb = n.getBytes(StandardCharsets.UTF_8);
        byte[] salt = new byte[key.length + 1 + nb.length];
        System.arraycopy(key, 0, salt, 0, key.length);
        System.arraycopy(nb, 0, salt, key.length + 1, nb.length);
        byte[] h = AccessControl.pbkdf2(password, salt, ITERATIONS);
        StringBuilder sb = new StringBuilder(32);
        for (int i = 0; i < 16; i++) {
            sb.append(String.format("%02x", h[i]));
        }
        return sb.toString();
    }

    /** The folder of the player with this id: a hash of the id (32 hex digits). */
    static String folderOf(String id) {
        try {
            byte[] h = java.security.MessageDigest.getInstance("SHA-256").digest(id.getBytes(StandardCharsets.US_ASCII));
            StringBuilder sb = new StringBuilder(32);
            for (int i = 0; i < 16; i++) {
                sb.append(String.format("%02x", h[i]));
            }
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    /** The player with this id (a sign-in cookie's), or null. */
    synchronized Info find(String id) {
        if (id == null || !ID.matcher(id).matches()) {
            return null;
        }
        String folder = folderOf(id);
        // A folder from before folders were named by a hash of the id (named by the id itself):
        // moved to its new name the first time its player is seen
        Path old = root.resolve(id);
        if (Files.isRegularFile(old.resolve(INFO)) && !Files.exists(root.resolve(folder))) {
            try {
                Files.move(old, root.resolve(folder));
                logger.info("Quake II: player folder moved to {}", folder);
            } catch (IOException e) {
                logger.warn("Quake II: could not move a player's folder to {}: {}", folder, e.getMessage());
            }
        }
        return read(id, folder);
    }

    /** A player's folder and its {@value #INFO}, or null if it isn't a player's. */
    private Info read(String id, String folder) {
        if (!ID.matcher(folder).matches()) {
            return null;
        }
        Path dir = root.resolve(folder);
        Path f = dir.resolve(INFO);
        if (!Files.isRegularFile(f)) {
            return null;
        }
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(f)) {
            p.load(in);
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
        Info i = new Info(id, folder, dir);
        i.name = p.getProperty("name", "Player");
        i.created = parseLong(p.getProperty("created"));
        i.lastPlayed = parseLong(p.getProperty("lastPlayed"));
        if (i.lastPlayed <= 0) {
            // Missing or damaged: when the file was last written, not "never" (which would
            // delete the saves at the next sweep)
            try {
                i.lastPlayed = Files.getLastModifiedTime(f).toMillis();
            } catch (IOException e) {
                i.lastPlayed = System.currentTimeMillis();
            }
        }
        i.savesDeleted = parseLong(p.getProperty("savesDeleted"));
        i.savesDeletedDays = (int) parseLong(p.getProperty("savesDeletedDays"));
        return i;
    }

    /** A new player's folder (the caller has checked there is none). */
    synchronized Info create(String id, String name) throws IOException {
        String folder = folderOf(id);
        Info i = new Info(id, folder, root.resolve(folder));
        Files.createDirectories(i.dir);
        i.name = name.trim().replaceAll("\\s+", " ");
        i.created = System.currentTimeMillis();
        i.lastPlayed = i.created;
        write(i);
        logger.info("Quake II: new player {} (folder {})", i.name, folder);
        return i;
    }

    /** The player is playing now: their saves' days start again. */
    synchronized void touch(Info i) {
        Info now = read(i.id, i.folder);
        if (now != null) {
            now.lastPlayed = System.currentTimeMillis();
            try {
                write(now);
            } catch (IOException e) {
                logger.warn("Quake II: could not update player folder {}: {}", i.folder, e.getMessage());
            }
        }
    }

    /** A save in a player's folder: its game, slot, the map it was made on, and when. */
    static final class Save {
        final String game, slot, map;
        final long time;

        Save(String game, String slot, String map, long time) {
            this.game = game;
            this.slot = slot;
            this.map = map;
            this.time = time;
        }
    }

    /** The games whose saves the start page lists, and the slots a save can be in (the menus'). */
    static final Pattern SAVE_GAME = Pattern.compile("baseq2|xatrix|rogue");
    static final Pattern SAVE_SLOT = Pattern.compile("save([0-9]|1[0-5])|quick");

    /** A player's saves, newest first. */
    static List<Save> saves(Info i) {
        List<Save> out = new ArrayList<>();
        for (String game : new String[] {"baseq2", "xatrix", "rogue"}) {
            Path save = i.dir.resolve(game).resolve("save");
            if (!Files.isDirectory(save)) {
                continue;
            }
            try (Stream<Path> slots = Files.list(save)) {
                for (Path slot : (Iterable<Path>) slots::iterator) {
                    String name = slot.getFileName().toString();
                    Path ssv = slot.resolve("server.ssv");
                    if (SAVE_SLOT.matcher(name).matches() && Files.isRegularFile(ssv)) {
                        out.add(new Save(game, name, saveMap(ssv), Files.getLastModifiedTime(ssv).toMillis()));
                    }
                }
            } catch (IOException | java.io.UncheckedIOException e) {
                // those listed (a folder removed meanwhile)
            }
        }
        out.sort(Comparator.comparingLong((Save s) -> s.time).reversed());
        return out;
    }

    /** A save's server.ssv, if the player has that save. */
    static Path saveFile(Info i, String game, String slot) {
        if (game == null || slot == null || !SAVE_GAME.matcher(game).matches() || !SAVE_SLOT.matcher(slot).matches()) {
            return null;
        }
        Path f = i.dir.resolve(game).resolve("save").resolve(slot).resolve("server.ssv");
        return Files.isRegularFile(f) ? f : null;
    }

    /**
     * The map a save was made on, from its server.ssv: a 32-byte comment, then the server's map
     * command ("base2", "*base2$spawn" for a unit's next level, "ntro.cin+base1"); "" if unknown.
     */
    static String saveMap(Path ssv) {
        byte[] b = new byte[32 + 128];
        int n;
        try (InputStream in = Files.newInputStream(ssv)) {
            n = in.readNBytes(b, 0, b.length);
        } catch (IOException e) {
            return "";
        }
        int end = 32;
        while (end < n && b[end] != 0) {
            end++;
        }
        String cmd = end > 32 ? new String(b, 32, end - 32, StandardCharsets.ISO_8859_1) : "";
        if (cmd.startsWith("*")) {
            cmd = cmd.substring(1);
        }
        int plus = cmd.lastIndexOf('+');
        if (plus >= 0) {
            cmd = cmd.substring(plus + 1);
        }
        int dollar = cmd.indexOf('$');
        if (dollar >= 0) {
            cmd = cmd.substring(0, dollar);
        }
        if (cmd.endsWith(".bsp")) {
            cmd = cmd.substring(0, cmd.length() - 4);
        }
        cmd = cmd.toLowerCase(Locale.ROOT);
        return cmd.matches("[a-z0-9_]{1,32}") ? cmd : "";
    }

    /** Deletes one of the player's saves; false if there is no such save. */
    synchronized boolean deleteSave(Info i, String game, String slot) throws IOException {
        Path f = saveFile(i, game, slot);
        if (f == null) {
            return false;
        }
        deleteTree(f.getParent());
        return true;
    }

    /**
     * Deletes the saves of players who haven't played for {@code days} (0: kept forever), keeping
     * their folders. A player whose game is running (its home is in {@code playing}) is playing:
     * their days start again.
     */
    void sweep(int days, Collection<Path> playing) {
        long now = System.currentTimeMillis();
        try (Stream<Path> dirs = Files.list(root)) {
            for (Path dir : (Iterable<Path>) dirs::iterator) {
                String folder = dir.getFileName().toString();
                Info i;
                synchronized (this) {
                    i = read(null, folder);
                }
                if (i == null) {
                    continue;   // not a signed-in player's folder
                }
                if (playing.contains(dir)) {
                    touch(i);
                } else if (days > 0 && now - i.lastPlayed > days * DAY_MS) {
                    deleteSaves(folder, days);
                }
            }
        } catch (IOException | java.io.UncheckedIOException e) {
            // no players yet, or a folder removed meanwhile: the next sweep
        }
    }

    /** Deletes a player's saves, unless they have played since (checked under the lock). */
    private synchronized void deleteSaves(String folder, int days) {
        Info i = read(null, folder);
        if (i == null || System.currentTimeMillis() - i.lastPlayed <= days * DAY_MS || com.quake2.headless.GameServer.saveCount(i.dir) == 0) {
            return;
        }
        try (Stream<Path> games = Files.list(i.dir)) {
            for (Path g : (Iterable<Path>) games::iterator) {
                deleteTree(g.resolve("save"));
            }
            i.savesDeleted = System.currentTimeMillis();
            i.savesDeletedDays = days;
            write(i);
            logger.info("Quake II: deleted the saves of player {} (folder {}): {} days without play", i.name, folder, days);
        } catch (IOException e) {
            logger.warn("Quake II: could not delete the saves in player folder {}: {}", folder, e.getMessage());
        }
    }

    private void write(Info i) throws IOException {
        Properties p = new Properties();
        p.setProperty("name", i.name);
        p.setProperty("created", Long.toString(i.created));
        p.setProperty("lastPlayed", Long.toString(i.lastPlayed));
        if (i.savesDeleted > 0) {
            p.setProperty("savesDeleted", Long.toString(i.savesDeleted));
            p.setProperty("savesDeletedDays", Integer.toString(i.savesDeletedDays));
        }
        Path f = i.dir.resolve(INFO);
        Path tmp = i.dir.resolve(INFO + ".tmp");
        try (OutputStream out = Files.newOutputStream(tmp)) {
            p.store(out, "Ignition Quake II player (the folder is named by a hash of the player's id)");
        }
        Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private static void deleteTree(Path p) throws IOException {
        if (!Files.exists(p)) {
            return;
        }
        try (Stream<Path> s = Files.walk(p)) {
            for (Path x : (Iterable<Path>) s.sorted(Comparator.reverseOrder())::iterator) {
                Files.deleteIfExists(x);
            }
        }
    }

    private static long parseLong(String s) {
        try {
            return s == null ? 0 : Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
