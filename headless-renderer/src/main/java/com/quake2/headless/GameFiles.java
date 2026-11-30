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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The game's files as the engine sees them in {@code baseq2/}: the loose files, then the numbered
 * paks in order, a later pak replacing a file of the same name (as Yamagi's search path does).
 * Names are lower case.
 */
public final class GameFiles {

    /** One file: in a pak, or loose on disk. */
    public static final class Source {
        public final String name;
        public final long size;
        final PakFile.Entry inPak;
        final Path loose;

        Source(String name, long size, PakFile.Entry inPak, Path loose) {
            this.name = name;
            this.size = size;
            this.inPak = inPak;
            this.loose = loose;
        }

        public byte[] read() throws IOException {
            return inPak != null ? inPak.read() : Files.readAllBytes(loose);
        }

        /** Where it came from, for reports: "pak0.pak" or "loose". */
        public String origin() {
            return inPak != null ? inPak.pak.path.getFileName().toString() : "loose";
        }
    }

    private static final Pattern PAK = Pattern.compile("pak(\\d+)\\.pak", Pattern.CASE_INSENSITIVE);

    private final Map<String, Source> entries;
    private final List<Path> paks;

    private GameFiles(Map<String, Source> entries, List<Path> paks) {
        this.entries = entries;
        this.paks = paks;
    }

    /** Reads {@code <basedir>/baseq2} (any case): its numbered paks and the loose player models. */
    public static GameFiles load(Path basedir) throws IOException {
        return load(basedir, "baseq2");
    }

    /** Reads a game's folder, {@code <basedir>/<name>} (any case): its numbered paks and loose player models. */
    public static GameFiles load(Path basedir, String name) throws IOException {
        Path game = null;
        try (Stream<Path> s = Files.list(basedir)) {
            game = s.filter(p -> Files.isDirectory(p) && p.getFileName().toString().equalsIgnoreCase(name))
                    .findFirst().orElseThrow(() -> new IOException("No " + name + " folder in " + basedir));
        }
        Map<String, Source> entries = new LinkedHashMap<>();
        Path players = null;
        try (Stream<Path> s = Files.list(game)) {
            players = s.filter(p -> Files.isDirectory(p) && p.getFileName().toString().equalsIgnoreCase("players"))
                    .findFirst().orElse(null);
        }
        if (players != null) {
            Path root = game;
            try (Stream<Path> s = Files.walk(players)) {
                for (Path p : (Iterable<Path>) s.filter(Files::isRegularFile).sorted()::iterator) {
                    String n = root.relativize(p).toString().replace('\\', '/').toLowerCase(Locale.ROOT);
                    entries.put(n, new Source(n, Files.size(p), null, p));
                }
            }
        }
        List<Path> paks = new ArrayList<>();
        try (Stream<Path> s = Files.list(game)) {
            s.filter(p -> PAK.matcher(p.getFileName().toString()).matches())
                    .sorted(Comparator.comparingInt(GameFiles::pakNumber)).forEach(paks::add);
        }
        for (Path p : paks) {
            for (PakFile.Entry e : new PakFile(p).entries().values()) {
                entries.put(e.name, new Source(e.name, e.size, e, null));   // a later pak wins
            }
        }
        return new GameFiles(entries, paks);
    }

    private static int pakNumber(Path p) {
        Matcher m = PAK.matcher(p.getFileName().toString());
        return m.matches() ? Integer.parseInt(m.group(1)) : Integer.MAX_VALUE;
    }

    public Map<String, Source> entries() {
        return entries;
    }

    /** The original paks read, in order. */
    public List<Path> paks() {
        return paks;
    }

    public long totalSize() {
        return entries.values().stream().mapToLong(s -> s.size).sum();
    }

    /** Total size of the named files that exist here. */
    public long size(Collection<String> names) {
        long n = 0;
        synchronized (names) {
            for (String name : names) {
                Source s = entries.get(name);
                if (s != null) {
                    n += s.size;
                }
            }
        }
        return n;
    }
}
