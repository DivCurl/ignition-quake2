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

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * The games on the gateway. Single-player: one {@link GameServer} per player's session, started
 * when the session first connects and ended after it has been idle (no page connected) for a while;
 * a page that comes back within that time continues the game where it was. Co-op: one shared game
 * for every session. Each game's engine is compiled once ({@link Quake2Engine.Program}) for all its
 * games: baseq2's at the start, a mission pack's when one is first started.
 */
public final class GameServers implements AutoCloseable {

    /** Thrown when the game cap is reached. */
    public static final class FullException extends Exception {
        FullException(int max) {
            super("all " + max + " games are in use");
        }
    }

    private static final String COOP_ID = "coop";
    private static final java.security.SecureRandom RANDOM = new java.security.SecureRandom();

    private final Quake2Engine.Program program;
    private final Map<String, Quake2Engine.Program> programs = new ConcurrentHashMap<>();
    private final Path gameData;
    private final Path gamesDir;
    private final GameServer.Mode mode;
    private final String startMap;
    private volatile int maxGames;
    private volatile int idleSeconds;
    private final List<String> extraArgs;
    private final PrintStream log;
    private final Map<String, GameServer> games = new ConcurrentHashMap<>();
    private boolean closed;
    /** Games ended and no longer listed whose thread is still in its last frame */
    private final java.util.Set<GameServer> stopping = ConcurrentHashMap.newKeySet();
    private final ScheduledExecutorService cleaner = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "game-cleanup");
        t.setDaemon(true);
        return t;
    });

    /**
     * @param gamesDir the games' own folders go here; folders left by a previous run (one that
     *                 was stopped without ending its games) are removed now
     */
    public GameServers(Quake2Engine.Program program, Path gameData, Path gamesDir, GameServer.Mode mode, String startMap,
                       int maxGames, int idleSeconds, List<String> extraArgs, PrintStream log) throws IOException {
        this.program = program;
        programs.put(program.game(), program);
        this.gameData = gameData;
        this.gamesDir = gamesDir;
        if (Files.isDirectory(gamesDir)) {
            try (Stream<Path> s = Files.walk(gamesDir)) {
                s.sorted(Comparator.reverseOrder()).filter(p -> !p.equals(gamesDir)).forEach(p -> p.toFile().delete());
            }
        }
        this.mode = mode;
        this.startMap = startMap;
        this.maxGames = maxGames;
        this.idleSeconds = idleSeconds;
        this.extraArgs = List.copyOf(extraArgs);
        this.log = log;
        cleaner.scheduleWithFixedDelay(this::cleanUp, 5, 5, TimeUnit.SECONDS);
    }

    /**
     * The session's game, started (with the default options) if it has none: for pages that name
     * their own session, as the stand-alone harness's do.
     */
    public synchronized GameServer join(String session) throws FullException, IOException {
        String id = mode == GameServer.Mode.COOP ? COOP_ID : session;
        GameServer g = games.get(id);
        if (g != null && !g.ended()) {
            return g;
        }
        GameServer.Options o = new GameServer.Options();
        o.game = program.game();
        o.map = startMap;
        return start(id, o);
    }

    /** Starts a new game; its id is new and random. */
    public synchronized GameServer create(GameServer.Options options) throws FullException, IOException {
        String id;
        do {
            id = Long.toString(Math.abs(RANDOM.nextLong()), 36);
            id = id.substring(0, Math.min(10, id.length()));
        } while (games.containsKey(id));
        if (options.map == null) {
            options.map = options.game.equals(program.game()) ? startMap
                    : DataBuilder.START_MAPS.getOrDefault(options.game, startMap);
        }
        return start(id, options);
    }

    private GameServer start(String id, GameServer.Options options) throws FullException, IOException {
        if (closed) {
            throw new IOException("the games are stopping");   // a request that came in as the module stopped
        }
        // Games that ended by themselves stay listed until the next clean-up: not counted. Games
        // ended but still in their last frame (close() waits 5 s at most) are: their engines run
        stopping.removeIf(GameServer::stopped);
        if (games.values().stream().filter(g -> !g.ended()).count() + stopping.size() >= maxGames) {
            throw new FullException(maxGames);
        }
        // Single-player: the server keeps a quiet player a minute longer than the game is kept
        // while idle (the game is paused meanwhile). A match: a player gone quiet for a minute
        // leaves their slot to others (a reload within it takes the slot back)
        GameServer.Mode m = options.mode != null ? options.mode : mode;
        GameServer g = new GameServer(id, m, program(options.game), gameData, gamesDir, options,
                m == GameServer.Mode.SINGLE ? idleSeconds + 60 : 60, extraArgs, log);
        games.put(id, g);
        log.println("game " + id + " started (" + games.size() + " of " + maxGames + ")");
        return g;
    }

    /** A game's engine, compiled the first time it is asked for (about a second). */
    private Quake2Engine.Program program(String game) throws IOException {
        Quake2Engine.Program p = programs.get(game);
        if (p == null) {
            log.println("compiling the " + game + " engine");
            p = Quake2Engine.Program.fromClasspath(game, program.isCompiled());
            programs.put(game, p);
        }
        return p;
    }

    /** Ends a game now; false if there is no such game. */
    public boolean end(String id) {
        GameServer g = id == null ? null : games.remove(id);
        if (g == null) {
            return false;
        }
        g.close();
        stillRunning(g);
        log.println("game " + id + " ended (" + games.size() + " left)");
        return true;
    }

    /** A game just ended (closed): kept in {@link #stopping} while its thread runs on. */
    private void stillRunning(GameServer g) {
        if (!g.stopped()) {
            stopping.add(g);
        }
    }

    /**
     * Games ended but whose thread is still running (a long frame): a new game in the same
     * player's folder must wait for them.
     */
    public List<GameServer> stillStopping() {
        stopping.removeIf(GameServer::stopped);
        return new ArrayList<>(stopping);
    }

    /** The games, oldest first. */
    public List<GameServer> list() {
        List<GameServer> l = new ArrayList<>(games.values());
        l.sort(Comparator.comparingLong(GameServer::startedMillis));
        return l;
    }

    /**
     * Changes the game cap and the idle timeout (the gateway admin's settings). Running games keep
     * going over a lower cap; their servers' own timeout follows the new idle timeout.
     */
    public synchronized void setLimits(int maxGames, int idleSeconds) {
        this.maxGames = maxGames;
        this.idleSeconds = idleSeconds;
        for (GameServer g : games.values()) {
            if (g.mode() == GameServer.Mode.SINGLE) {
                g.command("timeout " + (idleSeconds + 60));
            }
        }
    }

    public int maxGames() {
        return maxGames;
    }

    public int idleSeconds() {
        return idleSeconds;
    }

    /** Games running now. */
    public int count() {
        return games.size();
    }

    /** The session's game, or null. */
    public GameServer find(String session) {
        if (mode == GameServer.Mode.COOP) {
            return games.get(COOP_ID);
        }
        return session == null ? null : games.get(session);
    }

    /** The games a browser started, oldest first. */
    public List<GameServer> ownedBy(String owner) {
        List<GameServer> l = new ArrayList<>();
        for (GameServer g : list()) {
            if (owner != null && owner.equals(g.owner())) {
                l.add(g);
            }
        }
        return l;
    }

    /** Measures each game's rates; ends games that have ended by themselves or been idle too long. */
    private void cleanUp() {
        for (GameServer g : new ArrayList<>(games.values())) {
            // Each game apart: an exception would otherwise end this task for good, and with it
            // every idle game's end
            try {
                g.sample();
                boolean idle = g.idleMillis() > idleSeconds * 1000L && !g.persistent();
                if (g.ended() || idle) {
                    games.remove(g.id(), g);
                    g.close();
                    stillRunning(g);
                    log.println("game " + g.id() + (idle ? " ended after " + idleSeconds + " s idle" : " ended")
                            + " (" + games.size() + " left)");
                }
            } catch (RuntimeException e) {
                log.println("game " + g.id() + ": cleanup failed: " + e);
            }
        }
    }

    /** All games' measurements as JSON (rates from the last sample, every 5 s). */
    public String json() {
        StringBuilder sb = new StringBuilder(String.format(Locale.ROOT,
                "{\"mode\":\"%s\",\"maxGames\":%d,\"idleSeconds\":%d,\"games\":[",
                mode.name().toLowerCase(Locale.ROOT), maxGames, idleSeconds));
        boolean first = true;
        for (GameServer g : games.values()) {
            sb.append(first ? "" : ",").append(g.json());
            first = false;
        }
        return sb.append("]}").toString();
    }

    @Override
    public void close() {
        synchronized (this) {
            closed = true;   // no game starts after this (one would run on with no clean-up)
        }
        cleaner.shutdownNow();
        for (GameServer g : games.values()) {
            g.close();
        }
        games.clear();
    }
}
