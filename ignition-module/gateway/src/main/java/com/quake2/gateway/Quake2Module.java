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

import com.quake2.headless.DataBuilder;
import com.quake2.headless.DataMetrics;
import com.quake2.headless.GameServer;
import com.quake2.headless.GameServers;
import com.quake2.headless.Quake2Engine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The module's state. In the background, once the game data is in place (user-lib/quake2/baseq2/,
 * the original paks): builds the packs the browsers download and the servers run from
 * ({@link DataBuilder}, only when the original data changed), compiles the engine, and opens
 * {@link GameServers}: a single-player game per player's session.
 *
 * <pre>
 * user-lib/quake2/
 *   baseq2/pak0.pak ...   the original game data (scripts/import-game-data, deploy-assets)
 *   packs/                the built packs and manifest (DataBuilder)
 *   games/                the folders of anonymous players' games, deleted as each ends
 *   metrics/metrics.jsonl the transfer metrics log (DataMetrics)
 *   metrics/history/      usage over time for the Metrics page, counts only (History)
 *   connections/          the admin's connection log, a file a day (ConnectionLog)
 *   branding/             optional logos under the start page header (up to 3)
 * user-lib/quake2-players/
 *   ID/                   each signed-in player's folder (Players): player.properties, saves
 *                         (baseq2/save/), the running unit's levels
 * user-lib/quake2-settings.properties   the master password (a salted hash), the play password,
 *                       the keys for play passes and players' ids, the admin's settings (AccessControl)
 * user-lib/quake2/connection-log.properties   the connection log's settings (ConnectionLog)
 * </pre>
 */
public final class Quake2Module {

    private static final Logger logger = LoggerFactory.getLogger("Quake2.Module");
    private static final Logger engineLog = LoggerFactory.getLogger("Quake2.Engine");

    public static final int MAX_GAMES = 8;
    public static final int IDLE_SECONDS = 600;
    public static final String START_MAP = "base1";

    private final File dir;
    private final Path packs;
    private final DataMetrics metrics;
    private final AccessControl access;
    private final Players players;
    /** The Metrics page's readings, its history (metrics/history/), and the connection log */
    private final UsageSource usage;
    private final History history;
    private final ConnectionLog connections;
    private final Thread preparer;
    /** The players' hourly sweep: saves past the admin's days are deleted */
    private final java.util.concurrent.ScheduledExecutorService sweeper =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "Quake2-Players");
                t.setDaemon(true);
                return t;
            });
    private final long startedMillis = System.currentTimeMillis();
    private volatile String status = "starting";
    private volatile String error;
    private volatile GameServers games;
    /** {@link #shutdown} has run (under this object's lock, with the preparer's last step) */
    private boolean stopped;
    private volatile long compileMs, dataMs;
    /** The games' reports and the game event tags (GatewayHook sets them at start) */
    private volatile GameReports reports;

    Quake2Module(File dir) throws IOException {
        this.dir = dir;
        this.packs = dir.toPath().resolve("packs");
        this.metrics = new DataMetrics(dir.toPath().resolve("metrics").resolve("metrics.jsonl"));
        this.access = new AccessControl(dir.toPath().resolveSibling("quake2-settings.properties").toFile());
        this.players = new Players(dir.toPath().resolveSibling("quake2-players"), access.playerKey());
        sweeper.scheduleWithFixedDelay(this::sweepPlayers, 1, 60, java.util.concurrent.TimeUnit.MINUTES);
        this.usage = new UsageSource(this);
        this.history = new History(new File(dir, "metrics/history"), usage, this::mapTitle);
        this.connections = new ConnectionLog(new File(dir, "connections"), new File(dir, "connection-log.properties"));
        connections.maps(id -> {
            GameServers g = games;
            GameServer s = g == null || id == null ? null : g.find(id);
            return s == null || s.ended() ? null : s.map();
        });
        preparer = new Thread(this::prepare, "Quake2-Prepare");
        preparer.setDaemon(true);
        preparer.start();
    }

    private void prepare() {
        try {
            Path baseq2 = dir.toPath().resolve("baseq2");
            String failedOn = null;
            while (true) {
                // Wait for the data (copied in later, by deploy-assets: picked up without a
                // restart), and for it to stop changing, so a copy in progress isn't read
                String seen = dataState(baseq2);
                while (seen == null || seen.equals(failedOn)) {
                    status = seen == null ? "no game data" : status;
                    Thread.sleep(10_000);
                    seen = dataState(baseq2);
                }
                Thread.sleep(5_000);
                if (!seen.equals(dataState(baseq2))) {
                    continue;   // still being copied
                }

                status = "preparing game data";
                error = null;
                long t0 = System.currentTimeMillis();
                int threads = Math.max(1, Runtime.getRuntime().availableProcessors() / 2);
                try {
                    boolean built = DataBuilder.buildIfNeeded(dir.toPath(), packs, threads,
                            line -> logger.info("Quake II data: {}", line));
                    dataMs = System.currentTimeMillis() - t0;
                    logger.info("Quake II: game data {} in {} ms", built ? "built" : "current", dataMs);
                    break;
                } catch (IOException e) {
                    // Damaged or incomplete data: say so, and try again when it changes
                    error = e.getMessage();
                    status = "game data error";
                    failedOn = seen;
                    logger.error("Quake II: the game data can't be used: {}", e.getMessage());
                }
            }

            status = "compiling engine";
            long t0 = System.currentTimeMillis();
            Quake2Engine.Program program = Quake2Engine.Program.fromClasspath(true);
            compileMs = System.currentTimeMillis() - t0;
            logger.info("Quake II: engine compiled in {} ms", compileMs);

            // The module stopped while the engine compiled (that doesn't heed the interrupt):
            // before the game manager, whose start clears the games folder a new instance may use
            synchronized (this) {
                if (stopped) {
                    return;
                }
            }
            AccessControl.Settings st = access.getSettings();
            GameServers made = new GameServers(program, packs, dir.toPath().resolve("games"), GameServer.Mode.SINGLE, START_MAP,
                    st.maxGames, st.idleMinutes * 60, List.of(), new PrintStream(new LogLines(), true, StandardCharsets.UTF_8));
            synchronized (this) {
                // The module stopped while the game manager was made: nothing would end it or its
                // clean-up thread
                if (stopped) {
                    made.close();
                    return;
                }
                games = made;
            }
            applySettings();   // an admin's save while the games were being made found none to apply to
            status = "ready";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Throwable t) {
            error = t.toString();
            status = "error";
            logger.error("Quake II: preparing failed: {}", t.getMessage(), t);
        }
    }

    /**
     * The original paks' names, sizes and times, or null without pak0.pak: equal states mean the
     * data hasn't changed.
     */
    private static String dataState(Path baseq2) throws IOException {
        if (!Files.isRegularFile(baseq2.resolve("pak0.pak"))) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        try (java.util.stream.Stream<Path> s = Files.list(baseq2)) {
            for (Path p : (Iterable<Path>) s.sorted()::iterator) {
                if (Files.isRegularFile(p)) {
                    sb.append(p.getFileName()).append(' ').append(Files.size(p)).append(' ')
                      .append(Files.getLastModifiedTime(p).toMillis()).append(';');
                }
            }
        }
        return sb.toString();
    }

    /**
     * "starting", "no game data", "preparing game data", "game data error" (see the error; tried
     * again when the data changes), "compiling engine", "ready" or "error".
     */
    public String status() {
        return status;
    }

    /** Seconds since the module started. */
    public long uptimeSeconds() {
        return (System.currentTimeMillis() - startedMillis) / 1000;
    }

    /** The gateway process's CPU, percent of the whole machine, or -1 if unknown. */
    public static double processCpuPercent() {
        java.lang.management.OperatingSystemMXBean os = ManagementFactory.getOperatingSystemMXBean();
        if (os instanceof com.sun.management.OperatingSystemMXBean) {
            double load = ((com.sun.management.OperatingSystemMXBean) os).getProcessCpuLoad();
            return load < 0 ? -1 : load * 100;
        }
        return -1;
    }

    /** What went wrong, or null. */
    public String error() {
        return error;
    }

    /** The games, or null until ready. */
    public GameServers games() {
        return games;
    }

    public DataMetrics metrics() {
        return metrics;
    }

    /** The master and play passwords and the admin's settings. */
    AccessControl access() {
        return access;
    }

    /** Signed-in players. */
    Players players() {
        return players;
    }

    /** The Metrics page's readings: pages linked to games. */
    UsageSource usage() {
        return usage;
    }

    /** Usage over time, for the Metrics page. */
    History history() {
        return history;
    }

    /** The admin's connection log. */
    ConnectionLog connections() {
        return connections;
    }

    /**
     * Deletes the saves of signed-in players who haven't played for the admin's days (their
     * folders stay); a player whose game is running is playing now.
     */
    void sweepPlayers() {
        try {
            List<Path> playing = new ArrayList<>();
            GameServers g = games;
            if (g != null) {
                for (GameServer s : g.list()) {
                    if (s.keepsSaves()) {
                        playing.add(s.userdir());
                    }
                }
            }
            players.sweep(access.getSettings().savesKeptDays, playing);
        } catch (RuntimeException e) {
            logger.warn("Quake II: the players' sweep failed: {}", e.toString());
        }
    }

    /** Applies the admin's settings to the games (when they are running). */
    synchronized void applySettings() {   // two saves at once: the last read is the last applied
        GameServers g = games;
        AccessControl.Settings st = access.getSettings();
        if (g != null) {
            g.setLimits(st.maxGames, st.idleMinutes * 60);
        }
    }

    private volatile java.util.Properties gameInfo;
    private volatile long gameInfoTime;

    /** The built data's {@value DataBuilder#GAME_INFO} (reread when it changes); empty without one. */
    private java.util.Properties gameInfo() {
        Path f = packs.resolve(DataBuilder.GAME_INFO);
        try {
            long t = Files.getLastModifiedTime(f).toMillis();
            if (gameInfo == null || t != gameInfoTime) {
                java.util.Properties p = new java.util.Properties();
                try (java.io.InputStream in = Files.newInputStream(f)) {
                    p.load(in);
                }
                gameInfo = p;
                gameInfoTime = t;
            }
            return gameInfo;
        } catch (IOException | RuntimeException e) {
            return new java.util.Properties();   // missing or damaged: no sizes, the page still works
        }
    }

    /** A game's music or movies ("music", "movies") in whole MB, from the built data; 0 if unknown. */
    long extrasMB(String game, String what) {
        try {
            return Math.round(Long.parseLong(gameInfo().getProperty(game + "." + what, "0")) / 1048576.0);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** A game's maps in campaign order (empty if unknown). */
    List<String> maps(String game) {
        String s = gameInfo().getProperty(game + ".maps", "");
        return s.isEmpty() ? List.of() : List.of(s.split(","));
    }

    /** The module's folder in the gateway's user-lib (quake2/). */
    File dir() {
        return dir;
    }

    void reports(GameReports r) {
        reports = r;
    }

    /** The games' reports and the game event tags; null before the gateway's start has set them. */
    GameReports reports() {
        return reports;
    }

    /** ThreeWave CTF can be hosted: its data is built and its engine is in the module. */
    boolean ctfAvailable() {
        return Files.isRegularFile(packs.resolve("ctf").resolve("pak0.pk3")) && Quake2Engine.Program.available("ctf");
    }

    /** A map's title ("The Edge"), or "". */
    String mapTitle(String game, String map) {
        return gameInfo().getProperty(game + ".title." + map, "");
    }

    /** A map's title in whichever game has it, or "" (the Metrics page's maps carry no game). */
    String mapTitle(String map) {
        for (String g : GAME_TITLES.keySet()) {
            String t = mapTitle(g, map);
            if (!t.isEmpty()) {
                return t;
            }
        }
        return "";
    }

    /** The game cap: the admin's setting. */
    int maxGames() {
        return access.getSettings().maxGames;
    }

    /** Up to this many logos under the start page header. */
    static final int MAX_BRANDING = 3;

    /**
     * The logos in user-lib/quake2/branding/ (PNG, JPEG or SVG), by name, at most
     * {@value #MAX_BRANDING}; the start page shows them and only these are served.
     */
    List<String> brandingFiles() {
        List<String> names = new ArrayList<>();
        File[] files = new File(dir, "branding").listFiles(File::isFile);
        if (files != null) {
            for (File f : files) {
                String n = f.getName().toLowerCase(Locale.ROOT);
                if (n.matches("[a-z0-9 ._-]{1,64}\\.(png|jpg|jpeg|svg)")) {
                    names.add(f.getName());
                }
            }
        }
        java.util.Collections.sort(names);
        return names.size() > MAX_BRANDING ? new ArrayList<>(names.subList(0, MAX_BRANDING)) : names;
    }

    /** A branding file, by a name {@link #brandingFiles} lists. */
    File brandingFile(String name) {
        return brandingFiles().contains(name) ? new File(new File(dir, "branding"), name) : null;
    }

    /** The built packs and manifest. */
    public Path packs() {
        return packs;
    }

    /** The games' names on the pages, by game folder. */
    public static final Map<String, String> GAME_TITLES = new LinkedHashMap<>();
    static {
        GAME_TITLES.put("baseq2", "Quake II");
        GAME_TITLES.put("xatrix", "The Reckoning");
        GAME_TITLES.put("rogue", "Ground Zero");
        GAME_TITLES.put("ctf", "ThreeWave CTF");
    }

    /**
     * The single-player games this gateway can start: baseq2, and each mission pack whose data is
     * built (its original paks were in user-lib/quake2/) and whose engine is in the module.
     * ThreeWave CTF is multiplayer only: it comes with multiplayer (M6).
     */
    public List<String> playableGames() {
        List<String> out = new ArrayList<>();
        out.add("baseq2");
        for (String g : List.of("xatrix", "rogue")) {
            if (Files.isRegularFile(packs.resolve(g).resolve("pak0.pk3")) && Quake2Engine.Program.available(g)) {
                out.add(g);
            }
        }
        return out;
    }

    /** The players' folders: their total size in bytes and their number, measured at most once a minute. */
    public long[] playerStorage() {
        long now = System.currentTimeMillis();
        long[] u = storageUse;
        if (u != null && now - storageTime < 60_000) {
            return u;
        }
        Path root = dir.toPath().resolveSibling("quake2-players");
        long bytes = 0, players = 0;
        if (Files.isDirectory(root)) {
            try (java.util.stream.Stream<Path> top = Files.list(root)) {
                players = top.filter(d -> Files.isRegularFile(d.resolve(Players.INFO))).count();   // signed-in players' folders
            } catch (IOException e) {
                // counted as none
            }
            try (java.util.stream.Stream<Path> all = Files.walk(root)) {
                bytes = all.filter(Files::isRegularFile).mapToLong(f -> {
                    try {
                        return Files.size(f);
                    } catch (IOException e) {
                        return 0;
                    }
                }).sum();
            } catch (IOException | java.io.UncheckedIOException e) {
                // a folder removed meanwhile: what was counted
            }
        }
        storageUse = new long[] {bytes, players};
        storageTime = now;
        return storageUse;
    }

    /** True when the players' folders have reached the admin's Player Storage: new players wait. */
    public boolean playerStorageFull() {
        return playerStorage()[0] >= (long) access.getSettings().playerStorageMB << 20;
    }

    private volatile long[] storageUse;
    private volatile long storageTime;

    /** Health as JSON. The error's detail and the data folder (paths on the gateway) only for the admin. */
    public String healthJson(boolean admin) {
        Runtime rt = Runtime.getRuntime();
        GameServers g = games;
        double load = ManagementFactory.getOperatingSystemMXBean().getSystemLoadAverage();
        return String.format(Locale.ROOT,
                "{\"module\":\"%s\",\"ignition\":\"%s\",\"status\":\"%s\",\"error\":%s,\"dataFolder\":%s,"
                        + "\"dataMs\":%d,\"compileMs\":%d,\"gateway\":{\"cores\":%d,\"loadAverage\":%.2f,\"processCpuPercent\":%.1f,"
                        + "\"gcCount\":%d,\"gcMs\":%d,"
                        + "\"heapUsedMB\":%d,\"heapMaxMB\":%d},\"games\":%s,\"data\":%s}",
                GatewayHook.getModuleVersion(), GatewayHook.getIgnitionVersion(), status,
                Json.string(error == null ? null : admin ? error : "see the gateway log"),
                Json.string(admin ? dir.getAbsolutePath() : null), dataMs, compileMs, rt.availableProcessors(), load,
                processCpuPercent(), gcTotals()[0], gcTotals()[1],
                (rt.totalMemory() - rt.freeMemory()) >> 20, rt.maxMemory() >> 20,
                g == null ? "null" : g.json(), metrics.json());
    }

    /** The JVM's garbage collections since it started: count and milliseconds, every collector. */
    static long[] gcTotals() {
        long n = 0, ms = 0;
        for (java.lang.management.GarbageCollectorMXBean b : ManagementFactory.getGarbageCollectorMXBeans()) {
            n += Math.max(0, b.getCollectionCount());
            ms += Math.max(0, b.getCollectionTime());
        }
        return new long[] {n, ms};
    }

    void shutdown() {
        preparer.interrupt();
        GameReports r = reports;
        if (r != null) {
            r.stop();
            if (r.tags() != null) {
                r.tags().close();   // the provider stays, with what projects put on its tags
            }
        }
        sweeper.shutdownNow();
        GameServers g;
        synchronized (this) {
            stopped = true;
            g = games;
            games = null;
        }
        if (g != null) {
            g.close();
        }
        history.close();       // a last reading: the games just ended count
        connections.close();   // what's open ends now
    }

    /** The engines' and the game manager's output, a line at a time, into the gateway log. */
    private static final class LogLines extends OutputStream {
        private final StringBuilder line = new StringBuilder();

        @Override
        public synchronized void write(int b) {
            if (b == '\n') {
                String s = line.toString();
                line.setLength(0);
                if (s.startsWith("[game ")) {
                    engineLog.debug(s);   // the engines' own console
                } else {
                    engineLog.info(s);    // games started and ended
                }
            } else if (b != '\r') {
                line.append((char) (b & 0xff));
            }
        }
    }
}
