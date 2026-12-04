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

package com.quake2.headless;

import com.dylibso.chicory.wasi.WasiExitException;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/**
 * One game: a Quake II dedicated server engine on its own thread, and the browser clients linked
 * to it. Each client is a virtual address on the game's own network (the server is 10.0.0.1:27910,
 * clients 10.0.1.N:27901); packets go both ways through {@link Link}s, one per WebSocket.
 *
 * <p>Single-player ({@link Mode#SINGLE}): Yamagi's single-player rules on a dedicated server
 * ({@code singleplayer 1}, one player slot). The player keeps one address for the life of the game,
 * so a page reload (a renderer switch) reconnects to the same slot and keeps the player's body,
 * inventory and position (engine patch 03). The game is paused while its player isn't in it: no
 * page connected, loading, or waiting for a map's data.
 *
 * <p>Matches, co-op ({@link Mode#COOP}) and deathmatch ({@link Mode#DEATHMATCH}; ThreeWave CTF is
 * deathmatch with the ctf game): up to {@link Options#maxPlayers} players, each browser with an
 * address of its own, kept for the life of the match (a reload takes its slot back); never paused.
 *
 * <p>Stalls: a pass of the game's loop that comes more than a server frame (100 ms) after the last
 * is counted, and the last few are kept with their time, how much of the wait was the engine's own
 * work, and the gateway's garbage collection meanwhile ({@link #json}). While a player's page has
 * the Player bar's Diagnostics on ({@link Link#diagnostics}), each is also written to the log.
 */
public final class GameServer implements AutoCloseable {

    public enum Mode { SINGLE, COOP, DEATHMATCH }

    public static final int SERVER_IP = (10 << 24) | 1;
    public static final int SERVER_PORT = 27910;
    public static final int CLIENT_PORT = 27901;
    /** The clients' addresses: 10.0.1.2 on, one added each (never ORed: 10.0.1.0 | 256 wraps back) */
    static final int CLIENT_NET = (10 << 24) + (1 << 8);
    /** The single player's address */
    static final int PLAYER_IP = CLIENT_NET + 2;
    /**
     * A match's browsers, at most this many a player slot over its life: each keeps its address
     * (a reload takes its slot back), so a stream of new browsers would otherwise use them up
     */
    static final int BROWSERS_PER_SLOT = 8;
    /** Packets from one browser waiting for the game's next frame, at most; more are dropped, as on a lossy link */
    static final int MAX_QUEUED = 256;
    /** And from all of a game's pages together (a page that reconnects starts its own count again) */
    static final int MAX_QUEUED_GAME = 2048;
    /** A packet from a browser this long or longer is dropped: Quake II's MAX_MSGLEN, the engine's buffer */
    static final int MAX_PACKET = 1400;
    /** A browser gone this long has lost its slot to the server's timeout (a minute): its address may go to another */
    static final long ADDRESS_REUSE_MS = 120_000;

    /**
     * Takes the games' reports (engine/g_headless.c: the level, the players, the deaths since the
     * last), each game's a few times a second on its own thread while a level runs. Must not wait.
     */
    public interface Reports {
        void report(GameServer game, String text);
    }

    /** Who takes the reports; null (the default): none are made */
    private static volatile Reports reports;
    /** A game's report this often */
    static final long REPORT_NANOS = 200_000_000L;

    /** Sets who takes the games' reports (null: none are made). */
    public static void reports(Reports r) {
        reports = r;
    }

    /** Where a game's packets for one browser go (its WebSocket). */
    public interface Sink {
        void send(byte[] packet);

        /** The game has ended or another page took the player over: close, saying why. */
        default void close(String reason) {
        }
    }

    /** A new game's settings. */
    public static final class Options {
        /** Single-player, co-op or deathmatch; null: the game manager's own mode */
        public Mode mode;
        /** A match's player slots (2 to 16) */
        public int maxPlayers = 8;
        /** A deathmatch's frag and time (minutes) limits; 0: none */
        public int fragLimit = 20, timeLimit = 15;
        /** A match kept running when no one is in it (the admin's choice); else ended when idle */
        public boolean persistent;
        /** A match with the game's cheats on ({@code cheats 1}: give, god and the like for its players) */
        public boolean cheats;
        /** The browser that started a match: it (or the admin) may end it */
        public String host;
        /** The game: baseq2, or a mission pack's folder ("xatrix", "rogue"), run by its own engine */
        public String game = "baseq2";
        /** The map it starts on; null: the game's first */
        public String map;
        /** 0 easy, 1 medium, 2 hard, 3 hard+ */
        public int skill = 1;
        /** The browser that started it: it alone may play or end it. Null: anyone */
        public String owner;
        /** The player's name, for the games list */
        public String player;
        /**
         * The player's own folder (the engine's home: saves, the running unit's levels, the
         * server's config), kept after the game. Null: a folder of the game's own, deleted with it
         * (an anonymous player's game: its saves last as long as the game)
         */
        public Path userdir;
        /**
         * Single-player: the full loadout (health, all weapons, full ammo and body armor) as the
         * new game's level begins, and again when the player loads that level's autosave after
         * dying there (a level started on its own begins with the blaster only)
         */
        public boolean kit;
        /**
         * A save in the player's folder to start from (its slot: "save0" to "save15", "quick"),
         * loaded instead of the map; {@link #map} is then the save's map, for the browser's packs
         */
        public String load;
    }

    /** One browser client's link to the game. */
    public final class Link {
        final int ip;
        final Sink sink;
        final AtomicLong bytesUp = new AtomicLong(), bytesDown = new AtomicLong();
        final AtomicLong packetsUp = new AtomicLong(), packetsDown = new AtomicLong(), dropped = new AtomicLong();
        /** Its packets in the game's queue now */
        final AtomicInteger queued = new AtomicInteger();
        long lastUp, lastDown;
        volatile double upKBs, downKBs;
        volatile boolean open = true, diagnostics;

        Link(int ip, Sink sink) {
            this.ip = ip;
            this.sink = sink;
        }

        /** A packet from the browser. */
        public void fromClient(byte[] packet) {
            if (!open) {
                return;
            }
            // Quake II's packets are under MAX_PACKET; a longer one would stop the engine reading
            // for its frame ("Oversize packet") while the rest wait
            if (packet.length >= MAX_PACKET) {
                dropped.incrementAndGet();
                return;
            }
            // Bounded: a browser sending faster than the game reads (or while it loads a map)
            // can't fill the gateway's memory; nor can its pages, one after another, together
            if (queued.incrementAndGet() > MAX_QUEUED) {
                queued.decrementAndGet();
                dropped.incrementAndGet();
                return;
            }
            if (queuedInGame.incrementAndGet() > MAX_QUEUED_GAME) {
                queuedInGame.decrementAndGet();
                queued.decrementAndGet();
                dropped.incrementAndGet();
                return;
            }
            bytesUp.addAndGet(packet.length);
            packetsUp.incrementAndGet();
            toServer.add(new Inbound(this, new Quake2Net.Packet(ip, CLIENT_PORT, packet)));
        }

        /** The browser is gone (its WebSocket closed). */
        public void close() {
            detach(this);
        }

        /** The page has the Player bar's Diagnostics on: the game logs its stalls while it is linked. */
        public void diagnostics(boolean on) {
            if (on && !diagnostics) {
                // Not "[game ...]": that is the engine's own console, which the module logs at debug level
                log.println("game " + id + " diagnostics on (" + address() + "): stalls go to this log");
            }
            diagnostics = on;
        }

        public String address() {
            return Quake2Net.format(ip, CLIENT_PORT);
        }
    }

    private final String id;
    private final Mode mode;
    private final Options options;
    private volatile String renderer = "";
    private volatile double cpuPercent;
    private final PrintStream log;
    /** A packet from a browser, with its link (whose queued count it is in) */
    private static final class Inbound {
        final Link link;
        final Quake2Net.Packet packet;

        Inbound(Link link, Quake2Net.Packet packet) {
            this.link = link;
            this.packet = packet;
        }
    }

    private final ConcurrentLinkedQueue<Inbound> toServer = new ConcurrentLinkedQueue<>();
    private final AtomicInteger queuedInGame = new AtomicInteger();
    private final ConcurrentLinkedQueue<String> commands = new ConcurrentLinkedQueue<>();
    private final Map<Integer, Link> links = new ConcurrentHashMap<>();
    private final AtomicInteger nextIp = new AtomicInteger(2);
    /** A match's players: each browser's address, and the name it joined with */
    private final Map<String, Integer> addresses = new ConcurrentHashMap<>();
    private final Map<String, String> names = new ConcurrentHashMap<>();
    /** A match's addresses with no page linked now, and since when */
    private final Map<Integer, Long> goneSince = new ConcurrentHashMap<>();
    private final AtomicLong cpuNanos = new AtomicLong(), frames = new AtomicLong();
    private final long started = System.currentTimeMillis();
    private final Thread thread;
    private final Path userdir;
    private final boolean ownUserdir;
    /** Why the game ended by itself, for its pages; null: the usual "The game has ended" */
    private volatile String endReason;
    /** How long a game started from a save has to be on a map before it is taken as failed */
    private static final long LOAD_WAIT_MS = 20_000;
    /** How long any game may run with no level before it is taken as failed (a level loads in seconds) */
    private static final long NO_MAP_MS = 90_000;
    /** Since when no level has been running; 0 while one is */
    private long noMapSince;
    /** A level has run: a save's 20 s to load are over */
    private boolean hadMap;
    /**
     * A player's folder this game's saves are copied to when it ends ({@link #keepSavesIn}); set
     * to {@link #NO_MORE} as the game ends, after which none may be set
     */
    private final java.util.concurrent.atomic.AtomicReference<Path> keepSavesIn = new java.util.concurrent.atomic.AtomicReference<>();
    private static final Path NO_MORE = java.nio.file.Paths.get("");
    private volatile boolean running = true, ended;
    private volatile long idleSince = System.currentTimeMillis();
    private volatile String currentMap = "";
    private volatile boolean paused;
    private volatile long memoryBytes;
    /** Since the player's page (re)attached: the server has seen it connect again */
    private volatile boolean rejoining, sawConnecting;
    /** The full equipment ({@link Options#kit}) has been given */
    private boolean kitGiven;
    /** When the next report is due ({@link Reports}) */
    private long nextReport;
    private long lastCpu, lastStatsTime = System.nanoTime();
    /** The longest wait between two passes of the game's loop since the last sample, and the
     *  waits over a server frame (100 ms) since the start: the gateway holding the game back */
    private volatile long maxGapNanos, sampledGapNanos;
    private final AtomicLong stalls = new AtomicLong();
    private static final long STALL_NANOS = 100_000_000L;
    /** The last stalls, newest last, as JSON objects */
    private final ArrayDeque<String> recentStalls = new ArrayDeque<>();
    private static final int KEEP_STALLS = 5;
    /** Stall lines written to the log this minute (at most {@link #LOG_STALLS_PER_MINUTE}) */
    private long logMinute;
    private int loggedThisMinute;
    private static final int LOG_STALLS_PER_MINUTE = 20;

    /**
     * Starts a game on its own thread.
     *
     * @param gamesDir       the folder for the folders of games without a player's folder
     *                       ({@link Options#userdir})
     * @param timeoutSeconds how long the server keeps a player who has gone quiet (the engine's
     *                       {@code timeout}): at least as long as games are kept while idle
     */
    public GameServer(String id, Mode mode, Quake2Engine.Program program, Path gameData, Path gamesDir, Options options,
                      int timeoutSeconds, List<String> extraArgs, PrintStream log) throws IOException {
        this.id = id;
        this.mode = options.mode != null ? options.mode : mode;
        this.options = options;
        this.log = log;
        this.ownUserdir = options.userdir == null;
        this.userdir = ownUserdir ? Files.createTempDirectory(Files.createDirectories(gamesDir), "game-" + id + "-")
                : Files.createDirectories(options.userdir);
        Quake2Engine.Config cfg = new Quake2Engine.Config();
        cfg.basedir = gameData;
        cfg.userdir = userdir;
        cfg.net = net;
        // allow_download 0: the browsers get their data over HTTP; the server's own download would
        // load any file a client names (a 19 MB cinematic) into the game's memory, for each client
        cfg.args.addAll(List.of("+set", "dedicated", "1", "+set", "port", Integer.toString(SERVER_PORT),
                "+set", "timeout", Integer.toString(timeoutSeconds), "+set", "allow_download", "0"));
        commands.add("allow_download 0");   // again after the configs it execs (the cvar is archived)
        String skill = Integer.toString(Math.max(0, Math.min(3, options.skill)));
        String slots = Integer.toString(Math.max(2, Math.min(16, options.maxPlayers)));
        if (this.mode == Mode.SINGLE) {
            cfg.args.addAll(List.of("+set", "singleplayer", "1", "+set", "skill", skill));
        } else if (this.mode == Mode.COOP) {
            cfg.args.addAll(List.of("+set", "coop", "1", "+set", "maxclients", slots, "+set", "skill", skill));
        } else {
            cfg.args.addAll(List.of("+set", "deathmatch", "1", "+set", "maxclients", slots,
                    "+set", "fraglimit", Integer.toString(Math.max(0, options.fragLimit)),
                    "+set", "timelimit", Integer.toString(Math.max(0, options.timeLimit))));
        }
        if (options.cheats && this.mode != Mode.SINGLE) {   // (single-player allows them already)
            cfg.args.addAll(List.of("+set", "cheats", "1"));
        }
        cfg.args.addAll(extraArgs);
        cfg.args.addAll(options.load != null && this.mode == Mode.SINGLE ? List.of("+load", options.load)
                : List.of("+map", options.map));
        cfg.stdout = new PrefixStream(log, "[game " + id + "] ");
        cfg.stderr = cfg.stdout;
        thread = new Thread(() -> run(program, cfg), "game-" + id);
        thread.setDaemon(true);
        thread.start();
    }

    /** The engine's network: packets from the browsers in, packets to them out. */
    private final Quake2Net net = new Quake2Net() {
        @Override
        public void send(int sock, int ip, int port, byte[] data) {
            Link l = links.get(ip);
            if (l != null && l.open) {
                l.bytesDown.addAndGet(data.length);
                l.packetsDown.incrementAndGet();
                l.sink.send(data);
            }
        }

        @Override
        public Packet receive(int sock) {
            Inbound in = sock == NS_SERVER ? toServer.poll() : null;
            if (in == null) {
                return null;
            }
            in.link.queued.decrementAndGet();
            queuedInGame.decrementAndGet();
            return in.packet;
        }
    };

    private void run(Quake2Engine.Program program, Quake2Engine.Config cfg) {
        try (Quake2Engine engine = new Quake2Engine(program, cfg)) {
            long n = 0, last = 0, lastWork = 0, gcBefore = gcMillis();
            while (running) {
                long t0 = System.nanoTime();
                if (last != 0) {
                    long gap = t0 - last;
                    if (gap > maxGapNanos) {
                        maxGapNanos = gap;
                    }
                    if (gap > STALL_NANOS) {
                        stalls.incrementAndGet();
                        long gc = gcMillis();
                        stalled(gap, lastWork, gc - gcBefore, engine.serverMap());
                        gcBefore = gc;
                    }
                }
                last = t0;
                // The baselines a stall is measured against, taken before the frame, so a map load
                // or a collection inside the frame shows in the next stall
                if ((n++ & 31) == 0) {
                    String before = currentMap;
                    currentMap = engine.serverMap();
                    // A campaign's end: a co-op server leaves its victory picture
                    // ("end.cin+victory.pcx") for no level (single-player stays on the picture)
                    if (currentMap.isEmpty() && before.endsWith(".pcx")) {
                        log.println("game " + id + ": the campaign is finished");
                        endReason = "The campaign is finished. Start a new game from the start page.";
                        break;
                    }
                    // No level running: a save that didn't load (deleted meanwhile, damaged), or a
                    // level the server dropped with an error. Its pages would wait on it, and a
                    // match kept running would never end: ended, with the reason
                    long now = System.currentTimeMillis();
                    if (!currentMap.isEmpty()) {
                        noMapSince = 0;
                        hadMap = true;
                    } else if (noMapSince == 0) {
                        noMapSince = now;
                    } else if (now - noMapSince > (options.load != null && !hadMap ? LOAD_WAIT_MS : NO_MAP_MS)) {
                        if (options.load != null && !hadMap) {
                            log.println("game " + id + ": the save " + options.load + " did not load");
                            endReason = "That save could not be loaded (it may have been deleted). Start a game from the start page.";
                        } else {
                            log.println("game " + id + ": no level running for " + NO_MAP_MS / 1000 + " s (the server stopped on an error)");
                            endReason = "The game's server stopped on an error. Start a new game from the start page.";
                        }
                        break;
                    }
                    memoryBytes = engine.memoryBytes();
                    gcBefore = gcMillis();
                }
                engine.frame();
                String cmd;
                while ((cmd = commands.poll()) != null) {
                    engine.command(cmd);
                }
                if (mode == Mode.SINGLE) {
                    int state = engine.serverClientState();
                    pauseWhileAway(state);
                    if (options.kit && kitDue(engine, state)) {
                        // As the player would type them (engine's hl_player); the game allows give
                        // in single-player. Not "give all": that hands out every key and powerup too
                        kitGiven = true;
                        commands.add("hl_player give health");
                        commands.add("hl_player give weapons");
                        commands.add("hl_player give ammo");
                        commands.add("hl_player give armor");
                    }
                }
                Reports r = reports;
                if (r != null && !currentMap.isEmpty() && System.nanoTime() >= nextReport) {
                    nextReport = System.nanoTime() + REPORT_NANOS;
                    r.report(this, engine.serverReport());
                }
                lastWork = System.nanoTime() - t0;
                cpuNanos.addAndGet(lastWork);
                frames.incrementAndGet();
                Thread.sleep(1);
            }
        } catch (WasiExitException e) {
            // Not "[game ...]" (the engine's own console, logged at debug level): seen at info
            log.println("game " + id + " exited with code " + e.exitCode());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException | Error e) {
            // An Error too (out of memory, a stack overflow in the engine): the game ends below
            // and its pages are told, rather than the thread dying with only the JVM's trace
            log.println("game " + id + " stopped: " + e);
            endReason = "The game's server stopped on an error. Start a new game from the start page.";
        } finally {
            ended = true;
            if (ownUserdir) {
                // Taken once and for all: a keepSavesIn after this answers false (its saves are gone)
                Path keep = keepSavesIn.getAndSet(NO_MORE);
                if (keep != null) {
                    try {
                        copySaves(userdir, keep);
                        log.println("game " + id + ": its saves were kept for the player who signed in");
                    } catch (IOException e) {
                        log.println("game " + id + ": could not keep its saves: " + e.getMessage());
                    }
                }
                deleteUserdir();
            }
        }
    }

    /**
     * Keeps a stall: {@code gap} between two passes of the loop, of which {@code work} was the last
     * pass's own (the engine's frame; the rest is the thread waiting: the gateway busy, or a pause of
     * the JVM's), with the garbage collection since shortly before. A changed map is a map load.
     */
    private void stalled(long gap, long work, long gcMs, String map) {
        boolean mapLoad = map != null && !map.equals(currentMap);
        String json = String.format(Locale.ROOT,
                "{\"t\":\"%s\",\"ms\":%d,\"engineMs\":%d,\"gcMs\":%d,\"map\":\"%s\",\"mapLoad\":%b}",
                Instant.now(), gap / 1_000_000L, work / 1_000_000L, gcMs, map == null ? "" : map, mapLoad);
        synchronized (recentStalls) {
            recentStalls.addLast(json);
            while (recentStalls.size() > KEEP_STALLS) {
                recentStalls.removeFirst();
            }
        }
        if (!diagnosing()) {
            return;
        }
        long minute = System.currentTimeMillis() / 60_000L;
        if (minute != logMinute) {
            logMinute = minute;
            loggedThisMinute = 0;
        }
        if (++loggedThisMinute <= LOG_STALLS_PER_MINUTE) {
            log.println(String.format(Locale.ROOT, "game %s stall: %d ms on %s (engine %d ms, waiting %d ms, GC %d ms)%s%s",
                    id, gap / 1_000_000L, map, work / 1_000_000L, (gap - work) / 1_000_000L, gcMs,
                    mapLoad ? ", map load" : "",
                    loggedThisMinute == LOG_STALLS_PER_MINUTE ? "; no more stall lines this minute" : ""));
        }
    }

    /** True while a linked page has Diagnostics on. */
    private boolean diagnosing() {
        for (Link l : links.values()) {
            if (l.open && l.diagnostics) {
                return true;
            }
        }
        return false;
    }

    /** The JVM's garbage collection so far, in milliseconds (all collectors). */
    private static long gcMillis() {
        long t = 0;
        for (GarbageCollectorMXBean b : ManagementFactory.getGarbageCollectorMXBeans()) {
            t += Math.max(0, b.getCollectionTime());
        }
        return t;
    }

    /**
     * Single-player: the game runs only while its player is in it. After the page (re)attaches,
     * the old connection still looks "in the game" until the reconnect takes the slot over, so the
     * player counts as back only once the server has seen it connecting and then in the game.
     */
    private void pauseWhileAway(int state) {
        if (rejoining) {
            if (state == 2 || state == 0) {
                sawConnecting = true;
            } else if (state == 3 && sawConnecting) {
                rejoining = false;
            }
        }
        boolean away = links.isEmpty() || rejoining || state != 3;
        if (away != paused) {
            paused = away;
            commands.add(away ? "paused 1" : "paused 0");
        }
    }

    /** The full loadout's level is still the player's: not left for another */
    private boolean kitLevel = true;
    /** A load of the autosave seen ({@link Quake2Engine#serverLoads}), and the player out of the
     *  game since: the loadout follows when they're back in */
    private boolean kitAfterLoad, kitLoadLeft;
    private int loadsSeen;

    /**
     * Single-player: whether the full loadout ({@link Options#kit}) is due, given the player's
     * state (3: in the game). Once as the new game's level begins; again when the player loads
     * that level's autosave (save0, offered by the Load menu after dying), which brings it back
     * with the blaster alone. Not for other saves, which hold what the player had, and not once the
     * player has moved on from that level.
     */
    private boolean kitDue(Quake2Engine engine, int state) {
        if (!kitGiven) {
            return state == 3;
        }
        if (!kitLevel) {
            return false;
        }
        if (!currentMap.isEmpty() && !currentMap.equals(options.map)) {
            kitLevel = false;   // moved on: from here the game carries the inventory on itself
            return false;
        }
        int loads = engine.serverLoads();
        if (loads != loadsSeen) {
            loadsSeen = loads;
            kitAfterLoad = (loads & 1) == 1;
            kitLoadLeft = false;
        }
        if (!kitAfterLoad) {
            return false;
        }
        if (state != 3) {
            kitLoadLeft = true;   // the load has taken the player out; due once they're back
            return false;
        }
        if (!kitLoadLeft) {
            return false;         // asked for, not run yet
        }
        kitAfterLoad = false;
        return engine.serverMap().equals(options.map);
    }

    /**
     * Links a browser to this game. Single-player: a new page replaces the old one.
     *
     * @param renderer the page's renderer ("gles3", "soft"), for the games list
     */
    public synchronized Link attach(Sink sink, String renderer) {
        return attach(sink, renderer, null);
    }

    /**
     * Links a browser to this game. Single-player: a new page replaces the old one. A match: each
     * browser ({@code key}, its id; null: a new player each time) keeps one address, so a reload
     * takes its slot back (engine patch 03) instead of leaving it to time out.
     *
     * @return the link; null when a match has had its fill of browsers ({@link #BROWSERS_PER_SLOT})
     */
    public synchronized Link attach(Sink sink, String renderer, String key) {
        if (!running) {
            return null;   // ending (close() takes this lock): nothing would close this link
        }
        int ip;
        if (mode != Mode.SINGLE) {
            Integer known = key != null ? addresses.get(key) : null;
            if (known == null) {
                if (nextIp.get() - 2 < maxPlayers() * BROWSERS_PER_SLOT) {
                    known = CLIENT_NET + nextIp.getAndIncrement();
                } else {
                    known = reusableAddress();   // a match kept running meets new browsers for days
                    if (known == null) {
                        return null;
                    }
                }
                if (key != null) {
                    addresses.put(key, known);
                }
            }
            ip = known;
        } else {
            ip = PLAYER_IP;
            sawConnecting = false;
            rejoining = true;
        }
        this.renderer = renderer == null ? "" : renderer;
        Link l = new Link(ip, sink);
        goneSince.remove(ip);
        // Replaced in one step, so the game never looks empty (idle) in between
        Link old = links.put(ip, l);
        if (old != null) {
            old.open = false;
            old.sink.close(mode != Mode.SINGLE ? "You joined this match in another page" : "The game was opened in another page");
        }
        return l;
    }

    /**
     * An address whose browser has had no page linked for {@link #ADDRESS_REUSE_MS}: the server
     * has dropped it, so its slot is free. That browser gets a new address if it comes back.
     */
    private Integer reusableAddress() {
        long now = System.currentTimeMillis();
        for (Map.Entry<String, Integer> e : addresses.entrySet()) {
            Long since = goneSince.get(e.getValue());
            if (since != null && now - since >= ADDRESS_REUSE_MS && !links.containsKey(e.getValue())) {
                addresses.remove(e.getKey());
                names.remove(e.getKey());
                goneSince.remove(e.getValue());
                return e.getValue();
            }
        }
        return null;
    }

    private synchronized void detach(Link l) {
        l.open = false;
        if (links.remove(l.ip, l)) {
            goneSince.put(l.ip, System.currentTimeMillis());
            if (links.isEmpty()) {
                idleSince = System.currentTimeMillis();
            }
        }
    }

    /** A server console command, run on the game's thread. */
    public void command(String text) {
        commands.add(text);
    }

    public String id() {
        return id;
    }

    public boolean ended() {
        return ended;
    }

    /** {@link #close} has begun: no page may link to it now. */
    public boolean closing() {
        return !running;
    }

    /** The map the game is on ("" while it starts). */
    public String map() {
        return currentMap;
    }

    /** The map it was started on, or the map of the save it was started from (the game's first if unknown). */
    public String startMap() {
        return options.map;
    }

    /** Milliseconds with no browser linked (0 while one is). */
    public synchronized long idleMillis() {
        return links.isEmpty() ? System.currentTimeMillis() - idleSince : 0;
    }

    public int players() {
        return links.size();
    }

    /** The browser that started the game, or null. */
    public String owner() {
        return options.owner;
    }

    /** The player's name, or null. */
    public String player() {
        return options.player;
    }

    /** The game: "baseq2", or a mission pack's folder. */
    public String game() {
        return options.game;
    }

    public Mode mode() {
        return mode;
    }

    /** A match's player slots (1 for single-player). */
    public int maxPlayers() {
        return mode == Mode.SINGLE ? 1 : Math.max(2, Math.min(16, options.maxPlayers));
    }

    /** A deathmatch's limits. */
    public int fragLimit() {
        return options.fragLimit;
    }

    public int timeLimit() {
        return options.timeLimit;
    }

    /** A match kept running when empty. */
    public boolean persistent() {
        return options.persistent;
    }

    /** The browser that started a match, or null. */
    public String host() {
        return options.host;
    }

    /** A browser joins a match under a name (shown in the matches list while it plays). */
    public void joining(String browser, String name) {
        if (browser == null) {
            return;
        }
        synchronized (this) {
            // Bounded as the addresses are: a join never followed by a page gives way to a new one,
            // and past that the name isn't kept (the player shows as "Player")
            int cap = maxPlayers() * BROWSERS_PER_SLOT;
            if (!names.containsKey(browser) && names.size() >= cap) {
                names.keySet().stream().filter(k -> !addresses.containsKey(k)).findFirst().ifPresent(names::remove);
                if (names.size() >= cap) {
                    return;
                }
            }
            names.put(browser, name == null || name.isBlank() ? "Player" : name);
        }
    }

    /** The name a browser joined a match with, or null. */
    public String joinedName(String browser) {
        return browser == null ? null : names.get(browser);
    }

    /** The names of a match's players with a page connected. */
    public synchronized List<String> playerNames() {
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, Integer> e : addresses.entrySet()) {
            Link l = links.get(e.getValue());
            if (l != null && l.open) {
                out.add(names.getOrDefault(e.getKey(), "Player"));
            }
        }
        return out;
    }

    /** The engine's home folder: the player's folder, or the game's own. */
    public Path userdir() {
        return userdir;
    }

    /** The game's thread has finished (after {@link #close}, which waits 5 s at most). */
    public boolean stopped() {
        return !thread.isAlive();
    }

    /** The game's saves are kept after it: it runs in a player's folder (not its own). */
    public boolean keepsSaves() {
        return !ownUserdir;
    }

    /**
     * An anonymous game whose player has signed in: its saves (those made so far and any made
     * later) are copied to the player's folder when it ends, before its own folder is deleted.
     */
    public boolean keepSavesIn(Path playerHome) {
        if (!ownUserdir) {
            return false;
        }
        for (;;) {
            Path now = keepSavesIn.get();
            if (now == NO_MORE) {
                return false;   // ended meanwhile: its saves went with it
            }
            if (keepSavesIn.compareAndSet(now, playerHome)) {
                return true;
            }
        }
    }

    /** This game's saves go to that player's folder when it ends ({@link #keepSavesIn}). */
    public boolean keepsSavesFor(Path playerHome) {
        return playerHome != null && playerHome.equals(keepSavesIn.get());
    }

    /** The saves in this game's home folder, but "current". */
    public int saveCount() {
        return saveCount(userdir);
    }

    /** The saves in an engine home folder (any game's: GAME/save/SLOT/server.ssv), but "current". */
    public static int saveCount(Path home) {
        int n = 0;
        try (Stream<Path> games = Files.list(home)) {
            for (Path g : (Iterable<Path>) games::iterator) {
                Path save = g.resolve("save");
                if (!Files.isDirectory(save)) {
                    continue;
                }
                try (Stream<Path> slots = Files.list(save)) {
                    n += (int) slots.filter(s -> !s.getFileName().toString().equals("current")
                            && Files.isRegularFile(s.resolve("server.ssv"))).count();
                }
            }
        } catch (IOException | java.io.UncheckedIOException e) {
            // those counted (a folder removed meanwhile)
        }
        return n;
    }

    /**
     * Copies the saves in an engine home folder (GAME/save/SLOT/, but "current") into another,
     * replacing slots of the same name unless the one there is newer (the player saved there
     * since, in another browser). Each slot is copied beside its place and then moved in, so a
     * failed copy leaves the slot as it was.
     */
    public static void copySaves(Path fromHome, Path toHome) throws IOException {
        try (Stream<Path> games = Files.list(fromHome)) {
            for (Path g : (Iterable<Path>) games::iterator) {
                Path save = g.resolve("save");
                if (!Files.isDirectory(save)) {
                    continue;
                }
                try (Stream<Path> slots = Files.list(save)) {
                    for (Path slot : (Iterable<Path>) slots::iterator) {
                        String name = slot.getFileName().toString();
                        if (name.equals("current") || !Files.isRegularFile(slot.resolve("server.ssv"))) {
                            continue;
                        }
                        Path to = toHome.resolve(g.getFileName().toString()).resolve("save").resolve(name);
                        Path theirs = to.resolve("server.ssv");
                        if (Files.isRegularFile(theirs) && Files.getLastModifiedTime(theirs).compareTo(
                                Files.getLastModifiedTime(slot.resolve("server.ssv"))) > 0) {
                            continue;   // the player's own is newer
                        }
                        Path tmp = to.resolveSibling(name + ".copying");
                        deleteTree(tmp);
                        Files.createDirectories(tmp);
                        try (Stream<Path> files = Files.list(slot)) {
                            for (Path f : (Iterable<Path>) files::iterator) {
                                if (Files.isRegularFile(f)) {
                                    Files.copy(f, tmp.resolve(f.getFileName().toString()));
                                }
                            }
                        }
                        deleteTree(to);
                        Files.move(tmp, to);
                    }
                }
            }
        }
    }

    /**
     * The saves in the game's home folder, for the browser client's Load and Save menus, as JSON:
     * {"saves": {"save0": "ENTERING Outer Base", "quick": "12:34 11-28  Outer Base", ...}}, each
     * the comment the menus show (the first 32 bytes of the save's server.ssv). The running
     * unit's levels ("current") aren't a save.
     */
    public String savesJson() {
        StringBuilder sb = new StringBuilder("{\"saves\":{");
        Path dir = userdir.resolve(options.game).resolve("save");
        if (Files.isDirectory(dir)) {
            try (Stream<Path> s = Files.list(dir)) {
                int n = 0;
                for (Path slot : (Iterable<Path>) s.sorted()::iterator) {
                    String name = slot.getFileName().toString();
                    Path ssv = slot.resolve("server.ssv");
                    if (name.equals("current") || !SAVE_NAME.matcher(name).matches() || !Files.isRegularFile(ssv)) {
                        continue;
                    }
                    byte[] head = new byte[32];
                    int len;
                    try (java.io.InputStream in = Files.newInputStream(ssv)) {
                        len = in.readNBytes(head, 0, 32);
                    }
                    int end = 0;
                    while (end < len && head[end] != 0) {
                        end++;
                    }
                    String comment = new String(head, 0, end, java.nio.charset.StandardCharsets.ISO_8859_1);
                    sb.append(n++ > 0 ? "," : "").append(DataMetrics.quote(name)).append(':').append(DataMetrics.quote(comment));
                }
            } catch (IOException e) {
                // the saves listed so far
            }
        }
        return sb.append("}}").toString();
    }

    private static final java.util.regex.Pattern SAVE_NAME = java.util.regex.Pattern.compile("[A-Za-z0-9_]{1,31}");

    public int skill() {
        return options.skill;
    }

    /** The renderer of the page that last joined ("gles3", "soft"), or "". */
    public String renderer() {
        return renderer;
    }

    public boolean paused() {
        return paused;
    }

    /** When the game started (System.currentTimeMillis). */
    public long startedMillis() {
        return started;
    }

    /** Percent of one core, over the last sample ({@link #sample}). */
    public double cpuPercent() {
        return cpuPercent;
    }

    /** Waits over a server frame (100 ms) between two passes of the game's loop, since it started. */
    public long stalls() {
        return stalls.get();
    }

    public long memoryBytes() {
        return memoryBytes;
    }

    /** Traffic to the browsers, KB/s over the last sample. */
    public double downKBs() {
        double t = 0;
        for (Link l : links.values()) {
            t += l.downKBs;
        }
        return t;
    }

    /** Traffic from the browsers, KB/s over the last sample. */
    public double upKBs() {
        double t = 0;
        for (Link l : links.values()) {
            t += l.upKBs;
        }
        return t;
    }

    /** Measures CPU and traffic rates since the last sample; {@link GameServers} calls it every few seconds. */
    public synchronized void sample() {
        long now = System.nanoTime();
        double seconds = Math.max(1e-3, (now - lastStatsTime) / 1e9);
        long cpu = cpuNanos.get();
        cpuPercent = 100.0 * (cpu - lastCpu) / (seconds * 1e9);
        lastCpu = cpu;
        lastStatsTime = now;
        sampledGapNanos = maxGapNanos;
        maxGapNanos = 0;
        for (Link l : links.values()) {
            long up = l.bytesUp.get(), down = l.bytesDown.get();
            l.downKBs = (down - l.lastDown) / 1024.0 / seconds;
            l.upKBs = (up - l.lastUp) / 1024.0 / seconds;
            l.lastDown = down;
            l.lastUp = up;
        }
    }

    /** The game's measurements as JSON (rates from the last {@link #sample}). */
    public String json() {
        StringBuilder sb = new StringBuilder(String.format(Locale.ROOT,
                "{\"id\":\"%s\",\"mode\":\"%s\",\"game\":\"%s\",\"map\":\"%s\",\"skill\":%d,\"maxPlayers\":%d,\"renderer\":\"%s\",\"paused\":%b,"
                        + "\"cpuPercent\":%.2f,\"memoryMB\":%d,\"uptimeSeconds\":%d,\"idleSeconds\":%d,"
                        + "\"maxGapMs\":%d,\"stalls\":%d,\"recentStalls\":[%s],\"diagnostics\":%b,\"clients\":[",
                id, mode.name().toLowerCase(Locale.ROOT), options.game, currentMap, options.skill, maxPlayers(), renderer, paused, cpuPercent,
                memoryBytes >> 20, (System.currentTimeMillis() - started) / 1000, idleMillis() / 1000,
                sampledGapNanos / 1_000_000L, stalls.get(), recentStallsJson(), diagnosing()));
        boolean first = true;
        for (Link l : links.values()) {
            sb.append(first ? "" : ",").append(String.format(Locale.ROOT,
                    "{\"address\":\"%s\",\"downKBs\":%.2f,\"upKBs\":%.2f,\"bytesDown\":%d,\"bytesUp\":%d,\"droppedUp\":%d}",
                    l.address(), l.downKBs, l.upKBs, l.bytesDown.get(), l.bytesUp.get(), l.dropped.get()));
            first = false;
        }
        return sb.append("]}").toString();
    }

    private String recentStallsJson() {
        synchronized (recentStalls) {
            return String.join(",", recentStalls);
        }
    }

    /** Stops the game and frees its engine. */
    @Override
    public void close() {
        synchronized (this) {   // with attach: no page links after the ones closed here
            running = false;
            for (Link l : new ArrayList<>(links.values())) {
                l.open = false;
                l.sink.close(endReason != null ? endReason : "The game has ended");
            }
        }
        try {
            thread.join(5000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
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

    /** The game's own home folder (its config; saves later) goes with it */
    private void deleteUserdir() {
        try (Stream<Path> s = Files.walk(userdir)) {
            s.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        } catch (IOException e) {
            // left in the temp folder
        }
    }

    /** Prefixes each output line. */
    static final class PrefixStream extends OutputStream {
        private final PrintStream target;
        private final String prefix;
        private final StringBuilder line = new StringBuilder();

        PrefixStream(PrintStream target, String prefix) {
            this.target = target;
            this.prefix = prefix;
        }

        @Override
        public synchronized void write(int b) {
            if (b == '\n') {
                target.println(prefix + line);
                line.setLength(0);
            } else {
                char ch = (char) (b & 0x7f);
                line.append(ch < 32 && ch != '\t' ? '.' : ch);
            }
        }
    }
}
