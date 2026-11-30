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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Works out which game data files the client needs at start-up and for each map, by running the
 * engine itself: once to its menu, then once per map, logging every file it opens
 * ({@code fs_debug 1}). The game's own code decides what a map precaches (monsters, items,
 * sounds), so the lists hold for any game data, including mission packs and mods, with nothing
 * written by hand.
 *
 * <pre>
 * java -cp "target/classes;target/lib/*" com.quake2.headless.DataAnalyzer --basedir PATH [--threads N] [--out FILE]
 *      [--game xatrix] [--maps a,b] [--echo]
 * </pre>
 */
public final class DataAnalyzer {

    /** The files one run opened (lower-case names as in the paks). */
    public static final class Run {
        public final String name;
        public final Set<String> files = Collections.synchronizedSet(new TreeSet<>());
        public volatile boolean reachedGame;
        public volatile String error;

        Run(String name) {
            this.name = name;
        }
    }

    /** The result: start-up files, and each map's files. */
    public static final class Result {
        public final Run startup;
        public final Map<String, Run> maps;

        Result(Run startup, Map<String, Run> maps) {
            this.startup = startup;
            this.maps = maps;
        }
    }

    private static final Pattern OPENED = Pattern.compile("FS_FOpenFile: '([^']+)' \\(found in '([^']+)'\\)");
    /** A map that never gets into the game within this is reported (a safety net: on a busy gateway
     *  with many engines at once, a big map can take a minute) */
    private static final long MAP_TIMEOUT_NS = 180_000_000_000L;
    private static final int FRAMES_AFTER = 120;
    /** Print each run's console (but the file log), for finding out why a map fails: --echo */
    private static volatile boolean echo;

    private final Path basedir;
    private final int threads;
    private final String game;

    public DataAnalyzer(Path basedir, int threads) {
        this(basedir, threads, "baseq2");
    }

    /** Analyzes a game: baseq2, or a mission pack, run by its own engine (with baseq2 under it). */
    public DataAnalyzer(Path basedir, int threads, String game) {
        this.basedir = basedir;
        this.threads = threads;
        this.game = game;
    }

    /** The map names (without "maps/" and ".bsp") in the data, in name order. */
    public static List<String> maps(Map<String, ?> files) {
        List<String> maps = new ArrayList<>();
        for (String n : files.keySet()) {
            if (n.startsWith("maps/") && n.endsWith(".bsp") && n.indexOf('/', 5) < 0) {
                maps.add(n.substring(5, n.length() - 4));
            }
        }
        Collections.sort(maps);
        return maps;
    }

    public Result analyze(List<String> maps) throws Exception {
        Quake2Engine.Program program = Quake2Engine.Program.fromClasspath(game, true);
        Run startup = new Run("(start-up)");
        Map<String, Run> byMap = new ConcurrentHashMap<>();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> jobs = new ArrayList<>();
            jobs.add(pool.submit(() -> run(program, startup, List.of("+menu_main"), false)));
            for (String m : maps) {
                Run r = new Run(m);
                byMap.put(m, r);
                jobs.add(pool.submit(() -> run(program, r, List.of("+map", m), true)));
            }
            for (Future<?> f : jobs) {
                f.get();
            }
        } catch (InterruptedException e) {
            pool.shutdownNow();   // the module stopping: the queued maps aren't run
            throw e;
        } finally {
            pool.shutdown();
        }
        return new Result(startup, new TreeMap<>(byMap));
    }

    private Void run(Quake2Engine.Program program, Run run, List<String> args, boolean untilInGame) throws IOException {
        Quake2Engine.Config cfg = new Quake2Engine.Config();
        cfg.basedir = basedir;
        cfg.width = 320;
        cfg.height = 240;
        cfg.userdir = Files.createTempDirectory("q2analyze-");
        cfg.args.addAll(List.of("+set", "fs_debug", "1"));
        cfg.args.addAll(args);
        cfg.stdout = new LineCollector(run);
        cfg.stderr = OutputStream.nullOutputStream();
        try (Quake2Engine engine = new Quake2Engine(program, cfg)) {
            long start = System.nanoTime();
            int after = 0;
            while (System.nanoTime() - start < MAP_TIMEOUT_NS) {
                engine.frame();
                if (!untilInGame || engine.clientState() == 4) {
                    run.reachedGame = true;
                    if (++after >= FRAMES_AFTER) {
                        break;
                    }
                }
            }
            if (untilInGame && !run.reachedGame) {
                run.error = "never got into the game";
            }
        } catch (WasiExitException e) {
            run.error = "engine exited with code " + e.exitCode();
        } catch (RuntimeException e) {
            run.error = e.toString();
        } finally {
            deleteTree(cfg.userdir);
        }
        return null;
    }

    private static void deleteTree(Path dir) {
        try (Stream<Path> s = Files.walk(dir)) {
            s.sorted(Collections.reverseOrder()).forEach(p -> p.toFile().delete());
        } catch (IOException e) {
            // a temp folder; leave it
        }
    }

    /** Collects the names of files the engine opened from its console output. */
    static final class LineCollector extends OutputStream {
        private final Run run;
        private final ByteArrayOutputStream line = new ByteArrayOutputStream();

        LineCollector(Run run) {
            this.run = run;
        }

        @Override
        public synchronized void write(int b) {
            if (b == '\n') {
                String s = new String(line.toByteArray(), StandardCharsets.ISO_8859_1);
                if (echo && !s.startsWith("FS_")) {
                    System.out.println("[" + run.name + "] " + s);
                }
                Matcher m = OPENED.matcher(s);
                if (m.find()) {
                    run.files.add(m.group(1).toLowerCase(Locale.ROOT));
                }
                line.reset();
            } else {
                line.write(b);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        Path basedir = Path.of("../assets/quake2-data");
        int threads = Math.max(1, Runtime.getRuntime().availableProcessors() / 2);
        Path out = null;
        String game = "baseq2";
        List<String> only = null;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--basedir": basedir = Path.of(args[++i]); break;
                case "--threads": threads = Integer.parseInt(args[++i]); break;
                case "--out": out = Path.of(args[++i]); break;
                case "--game": game = args[++i]; break;
                case "--maps": only = List.of(args[++i].split(",")); break;
                case "--echo": echo = true; break;
                default: throw new IllegalArgumentException("unknown option " + args[i]);
            }
        }
        GameFiles files = GameFiles.load(basedir, game);
        List<String> maps = only != null ? only : maps(files.entries());
        System.out.printf(Locale.ROOT, "%d files (%.1f MB), %d maps; %d threads%n", files.entries().size(),
                files.totalSize() / 1048576.0, maps.size(), threads);
        long t0 = System.nanoTime();
        Result r = new DataAnalyzer(basedir, threads, game).analyze(maps);
        System.out.printf(Locale.ROOT, "analyzed in %.1f s%n", (System.nanoTime() - t0) / 1e9);
        report(files, r);
        if (out != null) {
            Files.writeString(out, toJson(r));
            System.out.println("wrote " + out);
        }
    }

    static void report(GameFiles files, Result r) {
        System.out.printf(Locale.ROOT, "start-up: %d files, %.1f MB%s%n", r.startup.files.size(),
                files.size(r.startup.files) / 1048576.0, r.startup.error == null ? "" : " (" + r.startup.error + ")");
        for (Run m : r.maps.values()) {
            System.out.printf(Locale.ROOT, "  %-10s %4d files %6.1f MB%s%n", m.name, m.files.size(),
                    files.size(m.files) / 1048576.0, m.error == null ? "" : "  FAILED: " + m.error);
        }
    }

    static String toJson(Result r) {
        StringBuilder sb = new StringBuilder("{\n\"startup\": ");
        appendList(sb, r.startup.files);
        sb.append(",\n\"maps\": {");
        boolean first = true;
        for (Run m : r.maps.values()) {
            sb.append(first ? "\n" : ",\n").append('"').append(m.name).append("\": ");
            appendList(sb, m.files);
            first = false;
        }
        return sb.append("\n}\n}\n").toString();
    }

    private static void appendList(StringBuilder sb, Set<String> files) {
        sb.append('[');
        boolean first = true;
        synchronized (files) {
            for (String f : files) {
                sb.append(first ? "" : ",").append('"').append(f).append('"');
                first = false;
            }
        }
        sb.append(']');
    }
}
