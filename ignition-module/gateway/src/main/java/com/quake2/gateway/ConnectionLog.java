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

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The connection log, for the admin: each game on a play page (its WebSocket into a single-player
 * game or a match, from opening to closing; a reload within a minute is the same connection) and
 * each start page visit without a game (from its first request until 5 minutes pass without one),
 * with the address, the name (the sign-in name, or the one typed to join a match; "Anonymous"
 * otherwise), the browser and OS shortened from the User-Agent, and the game and its maps (the
 * first, and the last when the game moved on).
 * <p>
 * JSON lines under {@code user-lib/quake2/connections/}, one file a day ({@code YYYY-MM-DD.jsonl},
 * the gateway's days): a line when a connection opens, another with its end. Days older than the
 * setting (7, 30 by default, 90 or 365) are deleted; Off records nothing more and keeps what's
 * there; Delete All Now empties the folder. Nothing here goes into the metrics or the gateway's
 * log. {@code X-Forwarded-For} and {@code X-Forwarded-Host} (for the same-origin check) are
 * believed only from the trusted proxies the admin lists.
 * <p>
 * Bounded, since the start page needs no password and a script can invent a new browser with
 * every request: at most {@value #DAY_ROWS} game connections and {@value #DAY_VISITS} start page
 * visits a day, and {@value #ADDRESS_VISITS} visits a day from one address (an IPv6 address by its
 * /64); what's over isn't recorded, only counted. Visits have caps of their own, so they can't
 * crowd out the games. The folder is capped at {@link #CAP} bytes, the oldest days going first. Each day's rows and bytes are kept
 * as running totals, and reading back holds one day's rows at a time.
 */
final class ConnectionLog implements AutoCloseable {

    private static final Logger logger = LoggerFactory.getLogger("Quake2.Connections");

    static final int[] KEEP_CHOICES = {0, 7, 30, 90, 365};
    static final int KEEP_DEFAULT = 30;
    /** A start page visit stays open this long after its last request */
    static final long VISIT_MS = 5 * 60_000L;
    /** A game's WebSocket closed and opened again this soon (a page reconnecting) is the same connection */
    static final long REJOIN_MS = 60_000L;
    /** Open start page visits at most, and open game connections at most (each kind its own) */
    static final int MAX_OPEN = 5000;
    /** Game connections and start page visits recorded a day at most (each its own), and visits a day from one address */
    static final int DAY_ROWS = 10_000, DAY_VISITS = 10_000, ADDRESS_VISITS = 500;
    /** The folder's size at most: past it, the oldest days go first */
    static final long CAP = 256L << 20;
    /** Lines read from one day's file at most (a day holds at most two lines a connection) */
    private static final int MAX_LINES = (DAY_ROWS + DAY_VISITS) * 3;
    private static final Pattern DAY_FILE = Pattern.compile("(\\d{4}-\\d{2}-\\d{2})\\.jsonl");
    private static final SecureRandom RANDOM = new SecureRandom();

    /** Where a request came from */
    static final class Where {
        final String addr, via, ua;

        Where(String addr, String via, String ua) {
            this.addr = addr;
            this.via = via;
            this.ua = ua;
        }
    }

    /**
     * A connection: open (in memory, its first line written) or read back from a day's file. game:
     * "start" (a start page visit), "single" or "match"; mode: a single-player game's game folder
     * ("baseq2", "xatrix", "rogue"), a match's "deathmatch", "coop" or "ctf"; map: the first map,
     * lastMap the map at the end when it was another.
     */
    static final class Conn {
        String id, name = "", addr = "", via = "", ua = "", game = "", match = "", map = "", mode = "", lastMap = "";
        boolean signed;
        long t0, t1;   // t1 0: open (or the gateway stopped before its end was written)
        String day;
        /** In memory: the browser and kind it's kept by; when it was last seen (visits), closed (games) */
        transient String key;
        transient long seen, closedAt;

        String json(boolean first) {
            if (!first) {
                return "{\"id\":\"" + id + "\",\"t1\":" + t1 + (lastMap.isEmpty() || lastMap.equals(map) ? "" : ",\"lastMap\":" + Json.string(lastMap)) + "}";
            }
            return "{\"id\":\"" + id + "\",\"t0\":" + t0 + ",\"name\":" + Json.string(name) + ",\"signed\":" + signed
                    + ",\"addr\":" + Json.string(addr) + (via.isEmpty() ? "" : ",\"via\":" + Json.string(via))
                    + ",\"ua\":" + Json.string(ua) + ",\"game\":" + Json.string(game) + (mode.isEmpty() ? "" : ",\"mode\":" + Json.string(mode))
                    + (match.isEmpty() ? "" : ",\"match\":" + Json.string(match)) + (map.isEmpty() ? "" : ",\"map\":" + Json.string(map)) + "}";
        }
    }

    private final File dir, settingsFile;
    private final ZoneId zone;
    private final LongSupplier clock;
    private final ScheduledExecutorService timer;
    /** A game's map now, by its id (null: ended or unknown): a connection's last map */
    private volatile Function<String, String> maps = x -> null;
    private volatile int keepDays = KEEP_DEFAULT;
    private volatile List<String> proxies = List.of();
    private volatile List<byte[][]> proxyNets = List.of();
    /** Open connections by key (visit:BROWSER, or game:BROWSER:MATCH) */
    private final Map<String, Conn> open = new ConcurrentHashMap<>();
    private final Object fileLock = new Object();
    private boolean closed;
    /** Under fileLock: each day's {connections, bytes}; today's visits and games, visits by address; refused since the start */
    private final TreeMap<String, long[]> days = new TreeMap<>();
    private String countedDay = "";
    private int dayVisits, dayGames;
    private final Map<String, Integer> visitsByAddress = new HashMap<>();
    private long refused;

    ConnectionLog(File dir, File settingsFile) {
        this(dir, settingsFile, ZoneId.systemDefault(), System::currentTimeMillis, true);
    }

    ConnectionLog(File dir, File settingsFile, ZoneId zone, LongSupplier clock, boolean timed) {
        this.dir = dir;
        this.settingsFile = settingsFile;
        this.zone = zone;
        this.clock = clock;
        load();
        try {
            Files.createDirectories(dir.toPath());
        } catch (IOException e) {
            logger.warn("Quake II: no connection log folder {}: {}", dir, e.getMessage());
        }
        count();
        sweep();
        if (timed) {
            timer = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "Quake2-Connections");
                t.setDaemon(true);
                return t;
            });
            timer.scheduleWithFixedDelay(() -> {
                try {   // an exception out of a scheduled task would stop it for good
                    sweep();
                } catch (Throwable e) {
                    logger.warn("Quake II: connection log chores failed: {}", e.toString());
                }
            }, 15, 15, TimeUnit.SECONDS);
        } else {
            timer = null;
        }
    }

    void maps(Function<String, String> maps) {
        this.maps = maps;
    }

    /** Recording (not Off): the start page shows its notice. */
    boolean recording() {
        return keepDays > 0;
    }

    int keepDays() {
        return keepDays;
    }

    String proxiesText() {
        return String.join(", ", proxies);
    }

    // ---------------------------------------------------------------- where from

    /**
     * The request's address: its remote address, or, from a trusted proxy, the first address in
     * X-Forwarded-For (read from the right) that isn't one of the trusted proxies; via is then
     * the proxy the gateway saw. Only address literals are believed.
     */
    Where where(String remote, String forwardedFor, String userAgent) {
        String addr = remote == null ? "" : remote, via = "";
        if (forwardedFor != null && !forwardedFor.isBlank() && trusted(addr)) {
            String[] hops = forwardedFor.split(",");
            String client = null;
            for (int i = hops.length - 1; i >= 0; i--) {
                String h = hops[i].trim();
                if (literal(h) == null) {
                    break;   // not an address: the chain can't be read further
                }
                client = h;
                if (!trusted(h)) {
                    break;
                }
            }
            if (client != null) {
                via = addr;
                addr = client;
            }
        }
        return new Where(clean(addr, 64), clean(via, 64), browser(userAgent));
    }

    Where where(HttpServletRequest req) {
        return where(req.getRemoteAddr(), joined(req, "X-Forwarded-For"), req.getHeader("User-Agent"));
    }

    /** The client's address, as {@link #where} reads it (the password lockouts count by it). */
    String address(HttpServletRequest req) {
        return where(req.getRemoteAddr(), joined(req, "X-Forwarded-For"), null).addr;
    }

    /**
     * Where the browser addressed this gateway, for the same-origin check: the Host header, and
     * from a trusted proxy (which may rewrite Host) also the X-Forwarded-Host it set (the last
     * one, the nearest proxy's). True if the page's origin (its host and port) is one of them.
     * A host without a port is the default port, as the origin's is: a proxy that drops the port
     * (nginx's {@code $host}) works only on the default port, as otherwise a page on another port of
     * the same host name (another site) would pass. Nobody else's X-Forwarded-Host is believed.
     */
    boolean sameHost(HttpServletRequest req, String authority) {
        if (authority == null || authority.isEmpty()) {
            return false;
        }
        String host = req.getHeader("Host");
        if (host != null && host.equalsIgnoreCase(authority)) {
            return true;
        }
        if (!trusted(req.getRemoteAddr())) {
            return false;
        }
        String fwd = joined(req, "X-Forwarded-Host");
        if (fwd != null) {
            String[] hops = fwd.split(",");
            String h = hops[hops.length - 1].trim();
            return h.equalsIgnoreCase(authority);
        }
        return false;
    }

    /**
     * Every line of a header joined with commas, as one list: a proxy may add a line of its own
     * rather than append to the client's (perhaps forged) one, and the list is read from the right.
     * A long one keeps its right-hand end, so a client's long line can't push the proxy's out.
     */
    private static String joined(HttpServletRequest req, String header) {
        java.util.Enumeration<String> e = req.getHeaders(header);
        if (e == null) {
            return req.getHeader(header);
        }
        StringBuilder sb = new StringBuilder();
        while (e.hasMoreElements()) {   // every line: the server bounds the request's headers
            String v = e.nextElement();
            if (v != null && !v.isBlank()) {
                sb.append(sb.length() > 0 ? "," : "").append(v);
            }
        }
        int start = 0;
        if (sb.length() > FORWARDED_MAX) {
            // The right-hand end, where the nearest proxies' entries are, cut between two entries
            start = sb.length() - FORWARDED_MAX;
            if (sb.charAt(start - 1) != ',') {
                int comma = sb.indexOf(",", start);
                start = comma < 0 ? sb.length() : comma + 1;
            }
        }
        return start >= sb.length() ? null : sb.substring(start);
    }

    /** A forwarded header's characters read at most */
    private static final int FORWARDED_MAX = 4096;

    private boolean trusted(String addr) {
        byte[] a = literal(addr);
        if (a == null) {
            return false;
        }
        for (byte[][] net : proxyNets) {
            if (inNet(a, net)) {
                return true;
            }
        }
        return false;
    }

    private static boolean inNet(byte[] a, byte[][] net) {
        byte[] base = net[0];
        int bits = net[1][0] & 0xff | (net[1][1] & 0xff) << 8;
        if (base.length != a.length) {
            return false;
        }
        for (int i = 0; i < a.length && bits > 0; i++, bits -= 8) {
            int mask = bits >= 8 ? 0xff : (0xff << (8 - bits)) & 0xff;
            if ((a[i] & mask) != (base[i] & mask)) {
                return false;
            }
        }
        return true;
    }

    private static final Pattern V4 = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");
    private static final Pattern V6 = Pattern.compile("\\[?[0-9A-Fa-f:.]{2,45}]?");

    /** An IP address literal's bytes, or null (never a name lookup). */
    static byte[] literal(String s) {
        if (s == null) {
            return null;
        }
        s = s.trim();
        boolean v4 = V4.matcher(s).matches();
        if (!v4 && !(V6.matcher(s).matches() && s.indexOf(':') >= 0)) {
            return null;
        }
        if (v4) {
            for (String part : s.split("\\.")) {
                if (Integer.parseInt(part) > 255) {
                    return null;
                }
            }
        }
        try {
            return InetAddress.getByName(s.startsWith("[") ? s.substring(1, s.length() - 1) : s).getAddress();
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Trusted proxies as typed (addresses or ranges, by commas or spaces): null if they'll do, else why not. */
    static String checkProxies(String text, List<String> out, List<byte[][]> nets) {
        for (String p : (text == null ? "" : text).split("[,\\s]+")) {
            if (p.isEmpty()) {
                continue;
            }
            String addr = p;
            int bits = -1;
            int slash = p.indexOf('/');
            if (slash >= 0) {
                addr = p.substring(0, slash);
                try {
                    bits = Integer.parseInt(p.substring(slash + 1));
                } catch (NumberFormatException e) {
                    return "Not an address or range: " + p;
                }
            }
            byte[] a = literal(addr);
            if (a == null || bits > a.length * 8 || slash >= 0 && bits < 0) {
                return "Not an address or range: " + p;
            }
            if (bits < 0) {
                bits = a.length * 8;
            }
            if (bits == 0) {   // every client could then choose its own address
                return "Not a proxy: " + p + " is every address. List the proxies' own addresses.";
            }
            if (out.size() >= 64) {
                return "At most 64 trusted proxies.";
            }
            out.add(p);
            nets.add(new byte[][] {a, {(byte) bits, (byte) (bits >> 8)}});
        }
        return null;
    }

    // Browsers by their own tokens, in this order (Edge and Opera say Chrome too, Chrome says Safari).
    // Possessive runs: a User-Agent is anyone's, and a pattern that backtracks costs the gateway
    private static final String[][] BROWSERS = {
        {"Edg(?:e|A|iOS)?/(\\d+)", "Edge"}, {"OPR/(\\d+)", "Opera"}, {"SamsungBrowser/(\\d+)", "Samsung Internet"},
        {"Firefox/(\\d+)", "Firefox"}, {"FxiOS/(\\d+)", "Firefox"}, {"CriOS/(\\d+)", "Chrome"}, {"Chrome/(\\d+)", "Chrome"},
        {"Version/(\\d++)(?:\\.\\d++)*+ (?:Mobile/\\S++ )?Safari/", "Safari"},
    };
    private static final String[][] SYSTEMS = {
        {"Windows", "Windows"}, {"Android", "Android"}, {"iPhone|iPad|iPod", "iOS"}, {"CrOS", "ChromeOS"},
        {"Mac OS X|Macintosh", "macOS"}, {"Linux|X11", "Linux"},
    };
    private static final Pattern[] BROWSER_RES = compile(BROWSERS), SYSTEM_RES = compile(SYSTEMS);
    /** User-Agent characters looked at, at most (a real one is a few hundred) */
    private static final int UA_MAX = 512;
    private static final Pattern TOOL = Pattern.compile("^([A-Za-z][A-Za-z0-9_.-]{0,20})/(\\d+(?:\\.\\d+)?)");

    /** The User-Agent shortened: "Chrome 142 · Windows", "Other (curl 8.9)", "Other". Nothing else of it is kept. */
    static String browser(String ua) {
        if (ua == null || ua.isBlank()) {
            return "Other";
        }
        if (ua.length() > UA_MAX) {   // anyone can send one, before any login
            ua = ua.substring(0, UA_MAX);
        }
        String os = "";
        for (int i = 0; i < SYSTEMS.length; i++) {
            if (SYSTEM_RES[i].matcher(ua).find()) {
                os = SYSTEMS[i][1];
                break;
            }
        }
        if (ua.startsWith("Mozilla/")) {
            for (int i = 0; i < BROWSERS.length; i++) {
                Matcher mt = BROWSER_RES[i].matcher(ua);
                if (mt.find()) {
                    return BROWSERS[i][1] + " " + mt.group(1) + (os.isEmpty() ? "" : " · " + os);
                }
            }
        } else {
            Matcher t = TOOL.matcher(ua);
            if (t.find()) {
                return "Other (" + t.group(1) + " " + t.group(2) + ")";
            }
        }
        return "Other" + (os.isEmpty() ? "" : " · " + os);
    }

    private static Pattern[] compile(String[][] table) {
        Pattern[] p = new Pattern[table.length];
        for (int i = 0; i < table.length; i++) {
            p[i] = Pattern.compile(table[i][0]);
        }
        return p;
    }

    private static String clean(String s, int max) {
        s = s == null ? "" : s.replaceAll("[^0-9A-Za-z:.\\[\\]%_-]", "");
        return s.length() > max ? s.substring(0, max) : s;
    }

    // ---------------------------------------------------------------- recording

    /** A start page load: a visit opens (or goes on) for the browser. */
    void visit(String browser, Where w, String signedName) {
        if (browser == null || !recording()) {
            return;
        }
        long now = clock.getAsLong();
        String key = "visit:" + browser;
        Conn c = open.get(key);
        if (c != null && now - c.seen <= VISIT_MS) {
            c.seen = now;
            return;
        }
        if (c != null) {
            end(c, c.seen);
        }
        c = new Conn();
        c.key = key;
        c.name = signedName != null ? signedName : "Anonymous";
        c.signed = signedName != null;
        c.game = "start";
        start(c, w, now);
    }

    /** Another request of the start page's (an action, a list): its visit goes on. */
    void seen(String browser) {
        if (browser == null) {
            return;
        }
        Conn c = open.get("visit:" + browser);
        long now = clock.getAsLong();
        if (c != null && now - c.seen <= VISIT_MS) {
            c.seen = now;
        }
    }

    /**
     * A play page's WebSocket into a game opened: game "single" or "match", mode as {@link Conn}'s.
     * Returns the connection's key for {@link #closed}.
     */
    String opened(String browser, String name, boolean signed, String gameId, String game, String mode, String map, Where w) {
        if (browser == null || gameId == null || !recording()) {
            return null;
        }
        long now = clock.getAsLong();
        String key = "game:" + browser + ":" + gameId;
        Conn c = open.get(key);
        if (c != null) {   // the page reconnected: the same connection
            c.closedAt = 0;
            return key;
        }
        c = new Conn();
        c.key = key;
        c.name = name == null || name.isEmpty() ? "Anonymous" : name;
        c.signed = signed;
        c.game = game;
        c.mode = mode == null ? "" : mode;
        c.match = gameId;   // the game's id, for single player too (its rows tell games apart)
        c.map = map == null ? "" : map;
        c.lastMap = c.map;
        start(c, w, now);
        return open.get(key) == c ? key : null;
    }

    /** That WebSocket closed: the connection ends unless the page opens another within a minute. */
    void closed(String key) {
        Conn c = key == null ? null : open.get(key);
        if (c != null && c.closedAt == 0) {
            lastMap(c);
            c.closedAt = clock.getAsLong();
        }
    }

    private void start(Conn c, Where w, long now) {
        String day = LocalDate.ofInstant(Instant.ofEpochMilli(now), zone).toString();
        boolean visit = "start".equals(c.game);
        synchronized (fileLock) {
            if (openOf(visit) >= MAX_OPEN || !admit(day, visit, w.addr)) {
                refused++;   // pages that invent browsers: counted, not recorded
                return;
            }
        }
        byte[] b = new byte[8];
        RANDOM.nextBytes(b);
        c.id = hex(b);
        c.t0 = now;
        c.seen = now;
        c.addr = w.addr;
        c.via = w.via;
        c.ua = w.ua;
        c.day = day;
        open.put(c.key, c);
        write(c.day, c.json(true));
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) {
            sb.append(Character.forDigit(x >> 4 & 15, 16)).append(Character.forDigit(x & 15, 16));
        }
        return sb.toString();
    }

    /** A game's connection: its game's map now, while the game runs. */
    private void lastMap(Conn c) {
        if (!"start".equals(c.game)) {
            String m = maps.apply(c.match);
            if (m != null && !m.isEmpty()) {
                c.lastMap = m;
            }
        }
    }

    private void end(Conn c, long t1) {
        if (open.remove(c.key, c)) {
            c.t1 = Math.max(c.t0, t1);
            if (c.closedAt == 0) {
                lastMap(c);   // closed with its page still open (Off, the gateway stopping): the map now
            }
            write(c.day, c.json(false));
        }
    }

    /** Open connections of one kind: start page visits, or games. */
    private int openOf(boolean visits) {
        if (open.size() < MAX_OPEN) {
            return open.size();
        }
        int n = 0;
        for (String k : open.keySet()) {
            if (k.startsWith("visit:") == visits) {
                n++;
            }
        }
        return n;
    }

    /** Under fileLock: a new connection on that day fits the limits (and is counted). */
    private boolean admit(String day, boolean visit, String addr) {
        if (!day.equals(countedDay)) {
            countedDay = day;
            visitsByAddress.clear();
            dayVisits = 0;
            dayGames = 0;
        }
        if (visit) {
            String net = network(addr);
            int v = visitsByAddress.getOrDefault(net, 0);
            if (dayVisits >= DAY_VISITS || v >= ADDRESS_VISITS) {
                return false;
            }
            visitsByAddress.put(net, v + 1);
            dayVisits++;
        } else {
            if (dayGames >= DAY_ROWS) {
                return false;
            }
            dayGames++;
        }
        days.computeIfAbsent(day, k -> new long[2])[0]++;
        return true;
    }

    /** What an address's visits are counted by: itself, or an IPv6 address's /64 (one home or host often has a whole one). */
    static String network(String addr) {
        byte[] a = literal(addr);
        if (a == null || a.length != 16) {
            return addr;
        }
        StringBuilder sb = new StringBuilder("v6:");
        for (int i = 0; i < 8; i++) {
            sb.append(Character.forDigit(a[i] >> 4 & 15, 16)).append(Character.forDigit(a[i] & 15, 16));
        }
        return sb.append("/64").toString();
    }

    private void write(String day, String line) {
        synchronized (fileLock) {
            if (closed || !recording()) {
                return;
            }
            byte[] b = (line + "\n").getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = new FileOutputStream(new File(dir, day + ".jsonl"), true)) {
                out.write(b);
                days.computeIfAbsent(day, k -> new long[2])[1] += b.length;
            } catch (IOException e) {
                logger.warn("Quake II: could not write the connection log: {}", e.getMessage());
            }
        }
    }

    /** At the start: each day's connections and bytes, a line at a time; today's visits by address. */
    private void count() {
        String today = LocalDate.ofInstant(Instant.ofEpochMilli(clock.getAsLong()), zone).toString();
        synchronized (fileLock) {
            days.clear();
            visitsByAddress.clear();
            dayVisits = 0;
            dayGames = 0;
            countedDay = today;
            for (File f : dayFiles()) {
                String day = f.getName().substring(0, 10);
                long n = 0;
                boolean isToday = day.equals(today);
                try (java.io.BufferedReader r = Files.newBufferedReader(f.toPath(), StandardCharsets.UTF_8)) {
                    String l;
                    for (int i = 0; i < MAX_LINES && (l = r.readLine()) != null; i++) {
                        if (l.contains("\"t0\":")) {
                            n++;
                            if (isToday && l.contains("\"game\":\"start\"")) {
                                dayVisits++;
                                Conn c = parseFirst(l);
                                if (c != null) {
                                    visitsByAddress.merge(network(c.addr), 1, Integer::sum);
                                }
                            } else if (isToday) {
                                dayGames++;
                            }
                        }
                    }
                } catch (IOException | RuntimeException e) {
                    logger.warn("Quake II: could not read {}: {}", f, e.toString());
                }
                days.put(day, new long[] {n, f.length()});
            }
        }
    }

    /** A connection's first line, or null. */
    private static Conn parseFirst(String l) {
        try {
            Object o = new History.Parser(l).parse();
            if (!(o instanceof Map) || !((Map<?, ?>) o).containsKey("t0")) {
                return null;
            }
            Map<?, ?> m = (Map<?, ?>) o;
            Conn c = new Conn();
            c.id = str(m.get("id"));
            c.t0 = lng(m.get("t0"));
            c.name = str(m.get("name"));
            c.signed = Boolean.TRUE.equals(m.get("signed"));
            c.addr = str(m.get("addr"));
            c.via = str(m.get("via"));
            c.ua = str(m.get("ua"));
            c.game = str(m.get("game"));
            c.mode = str(m.get("mode"));
            c.match = str(m.get("match"));
            c.map = str(m.get("map"));
            c.lastMap = c.map;
            return c.id.isEmpty() ? null : c;
        } catch (RuntimeException e) {
            return null;   // a torn line
        }
    }

    /** Under fileLock: a day's file deleted. */
    private void delete(File f) {
        if (f.delete() || !f.exists()) {
            days.remove(f.getName().substring(0, 10));
        } else {
            logger.warn("Quake II: could not delete {}", f);
        }
    }

    /** Every 15 s: visits gone quiet and games not reopened end; days past the setting are deleted. */
    void sweep() {
        long now = clock.getAsLong();
        for (Conn c : new ArrayList<>(open.values())) {
            if (c.closedAt == 0) {
                lastMap(c);
            }
            if ("start".equals(c.game) && now - c.seen > VISIT_MS) {
                end(c, c.seen);
            } else if (c.closedAt > 0 && now - c.closedAt > REJOIN_MS) {
                end(c, c.closedAt);
            }
        }
        int keep = keepDays;
        if (keep <= 0) {
            return;
        }
        LocalDate oldest = LocalDate.ofInstant(Instant.ofEpochMilli(now), zone).minusDays(keep - 1);
        String today = LocalDate.ofInstant(Instant.ofEpochMilli(now), zone).toString();
        synchronized (fileLock) {
            for (File f : dayFiles()) {
                Matcher mt = DAY_FILE.matcher(f.getName());
                if (mt.matches() && LocalDate.parse(mt.group(1)).isBefore(oldest)) {
                    delete(f);
                }
            }
            // The folder's cap: the oldest days first (never today's)
            List<File> left = dayFiles();
            for (int i = 0; i < left.size() && bytes() > CAP; i++) {
                if (!left.get(i).getName().startsWith(today)) {
                    delete(left.get(i));
                }
            }
        }
    }

    /** Under fileLock: the folder's bytes. */
    private long bytes() {
        long b = 0;
        for (long[] d : days.values()) {
            b += d[1];
        }
        return b;
    }

    private List<File> dayFiles() {
        File[] fs = dir.listFiles(f -> f.isFile() && DAY_FILE.matcher(f.getName()).matches());
        List<File> l = new ArrayList<>();
        if (fs != null) {
            l.addAll(java.util.Arrays.asList(fs));
        }
        l.sort((a, b) -> a.getName().compareTo(b.getName()));
        return l;
    }

    /** Delete All Now: every day's file, and the open connections (recorded again from their next request if on). */
    void deleteAll() {
        synchronized (fileLock) {
            open.clear();
            for (File f : dayFiles()) {
                delete(f);
            }
            visitsByAddress.clear();
            dayVisits = 0;
            dayGames = 0;
            refused = 0;
        }
    }

    // ---------------------------------------------------------------- settings

    /** Null if saved, else why not (nothing is saved then). */
    String update(int days, String proxyText) {
        boolean ok = false;
        for (int k : KEEP_CHOICES) {
            ok |= k == days;
        }
        if (!ok) {
            return "Keep connections 7, 30, 90 or 365 days, or Off.";
        }
        List<String> ps = new ArrayList<>();
        List<byte[][]> nets = new ArrayList<>();
        String bad = checkProxies(proxyText, ps, nets);
        if (bad != null) {
            return bad;
        }
        if (days == 0 && keepDays > 0) {
            // Off: what's open now ends here, so its rows are whole; nothing more is written
            long now = clock.getAsLong();
            for (Conn c : new ArrayList<>(open.values())) {
                end(c, "start".equals(c.game) ? c.seen : c.closedAt > 0 ? c.closedAt : now);
            }
        }
        keepDays = days;
        proxies = List.copyOf(ps);
        proxyNets = List.copyOf(nets);
        Properties p = new Properties();
        p.setProperty("keepDays", Integer.toString(days));
        p.setProperty("trustedProxies", String.join(",", ps));
        File tmp = new File(settingsFile.getPath() + ".tmp");
        try (OutputStream out = Files.newOutputStream(tmp.toPath())) {
            p.store(out, "Ignition Quake II connection log (keepDays 0 is Off)");
        } catch (IOException e) {
            return "Saved until the gateway restarts: could not write " + settingsFile.getName() + ".";
        }
        try {
            Files.move(tmp.toPath(), settingsFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            return "Saved until the gateway restarts: could not write " + settingsFile.getName() + ".";
        }
        logger.info("Quake II: connection log {} ({} trusted proxies)", days == 0 ? "off" : "kept " + days + " days", ps.size());
        sweep();
        return null;
    }

    private void load() {
        if (!settingsFile.isFile()) {
            return;
        }
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(settingsFile.toPath())) {
            p.load(in);
        } catch (IOException | IllegalArgumentException e) {
            logger.warn("Quake II: could not read {}: {}", settingsFile, e.getMessage());
            return;
        }
        try {
            int d = Integer.parseInt(p.getProperty("keepDays", Integer.toString(KEEP_DEFAULT)).trim());
            for (int k : KEEP_CHOICES) {
                if (k == d) {
                    keepDays = d;
                }
            }
        } catch (NumberFormatException e) {
            // the default
        }
        List<String> ps = new ArrayList<>();
        List<byte[][]> nets = new ArrayList<>();
        if (checkProxies(p.getProperty("trustedProxies", ""), ps, nets) == null) {
            proxies = List.copyOf(ps);
            proxyNets = List.copyOf(nets);
        }
    }

    // ---------------------------------------------------------------- reading back

    /**
     * Connections that started between from and to (ms), newest first, matching the filters (case
     * ignored), each handed to {@code each} until it answers false. One day's rows are held at a time.
     */
    void query(long from, long to, String name, String address, java.util.function.Predicate<Conn> each) {
        String n = name == null ? "" : name.trim().toLowerCase(java.util.Locale.ROOT);
        String a = address == null ? "" : address.trim().toLowerCase(java.util.Locale.ROOT);
        LocalDate d0 = LocalDate.ofInstant(Instant.ofEpochMilli(from), zone).minusDays(1);
        LocalDate d1 = LocalDate.ofInstant(Instant.ofEpochMilli(to), zone).plusDays(1);
        List<File> files = dayFiles();
        for (int i = files.size() - 1; i >= 0; i--) {
            File f = files.get(i);
            Matcher mt = DAY_FILE.matcher(f.getName());
            LocalDate d;
            try {
                d = LocalDate.parse(mt.matches() ? mt.group(1) : "");
            } catch (DateTimeParseException e) {
                continue;
            }
            if (d.isBefore(d0) || d.isAfter(d1)) {
                continue;
            }
            List<Conn> day = new ArrayList<>();
            for (Conn c : read(f)) {
                if (c.t0 >= from && c.t0 < to && (n.isEmpty() || c.name.toLowerCase(java.util.Locale.ROOT).contains(n))
                        && (a.isEmpty() || c.addr.toLowerCase(java.util.Locale.ROOT).contains(a) || c.via.toLowerCase(java.util.Locale.ROOT).contains(a))) {
                    day.add(c);
                }
            }
            day.sort((x, y) -> Long.compare(y.t0, x.t0));
            for (Conn c : day) {
                if (!each.test(c)) {
                    return;
                }
            }
        }
    }

    /** A day's connections: first lines, with their ends merged in; an open one's t1 stays 0. Read a line at a time. */
    private List<Conn> read(File f) {
        Map<String, Conn> byId = new LinkedHashMap<>();
        try (java.io.BufferedReader r = Files.newBufferedReader(f.toPath(), StandardCharsets.UTF_8)) {
            String l;
            for (int i = 0; i < MAX_LINES && (l = r.readLine()) != null; i++) {
                if (l.contains("\"t0\":")) {
                    Conn c = parseFirst(l);
                    if (c != null) {
                        byId.put(c.id, c);
                    }
                    continue;
                }
                try {
                    Object o = new History.Parser(l).parse();
                    if (o instanceof Map) {
                        Map<?, ?> m = (Map<?, ?>) o;
                        Conn c = byId.get(str(m.get("id")));
                        if (c != null) {
                            c.t1 = lng(m.get("t1"));
                            if (!str(m.get("lastMap")).isEmpty()) {
                                c.lastMap = str(m.get("lastMap"));
                            }
                        }
                    }
                } catch (RuntimeException e) {
                    // a torn line: skipped
                }
            }
        } catch (IOException | RuntimeException e) {
            return new ArrayList<>(byId.values());
        }
        return new ArrayList<>(byId.values());
    }

    /** Open now (by id), for "now" in the list. */
    Map<String, Conn> openNow() {
        Map<String, Conn> m = new HashMap<>();
        for (Conn c : open.values()) {
            if (c.closedAt == 0) {
                m.put(c.id, c);
            }
        }
        return m;
    }

    /** {connections, bytes, oldest day or ""} in the folder, from the running totals. */
    Object[] totals() {
        synchronized (fileLock) {
            long n = 0;
            for (long[] d : days.values()) {
                n += d[0];
            }
            return new Object[] {n, bytes(), days.isEmpty() ? "" : days.firstKey()};
        }
    }

    /** Connections not recorded since the gateway started: over the day's or an address's limit. */
    long refused() {
        synchronized (fileLock) {
            return refused;
        }
    }

    private static String str(Object o) {
        return o instanceof String ? (String) o : "";
    }

    private static long lng(Object o) {
        return o instanceof Number ? ((Number) o).longValue() : 0;
    }

    /** The gateway stops: what's open ends now. */
    @Override
    public void close() {
        if (timer != null) {
            timer.shutdownNow();
        }
        long now = clock.getAsLong();
        for (Conn c : new ArrayList<>(open.values())) {
            end(c, "start".equals(c.game) ? c.seen : c.closedAt > 0 ? c.closedAt : now);
        }
        synchronized (fileLock) {
            closed = true;
        }
    }
}
