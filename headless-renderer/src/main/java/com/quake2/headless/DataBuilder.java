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
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Builds the game data the gateway serves and runs: the original paks repacked into compressed
 * {@code .pk3} packs (zip files, which Yamagi Quake II reads natively), so the client can start
 * with only part of the data and fetch the rest during play.
 *
 * <ul>
 *   <li>{@code pak0.pk3}, the core: what start-up and the menus open, and every file at least
 *       {@value #CORE_MAPS} maps use.</li>
 *   <li>{@code pak1.pk3}..: one pack per map, in campaign order (followed from the maps' level
 *       exits, from the start map), holding the files that map needs and no earlier pack holds.
 *       A map can need an earlier map's pack too; the manifest lists each map's packs.</li>
 *   <li>The last pack: every file no map opened (demos, unused skins and sounds), so all the
 *       original data is still there.</li>
 * </ul>
 *
 * Which files a map needs comes from {@link DataAnalyzer}: the engine itself, loading each map.
 * The output folder holds {@code baseq2/pak*.pk3} and {@code manifest.json}; the gateway's server
 * engine mounts it as its game data, and browsers download the same files.
 *
 * <pre>
 * java -cp "target/classes;target/lib/*" com.quake2.headless.DataBuilder --basedir PATH --out PATH
 * </pre>
 */
public final class DataBuilder {

    /** Files used by at least this many maps go in the core pack. */
    public static final int CORE_MAPS = 5;
    /** Bumped when the output's layout changes, so old builds are rebuilt. */
    public static final int FORMAT = 7;
    /**
     * Each game's music and movies in bytes (the start page's Music & Movies labels), and its maps
     * with their titles (the start page's map choices)
     */
    public static final String GAME_INFO = "games.properties";
    private static final Pattern MESSAGE = Pattern.compile("\"message\"\\s+\"([^\"]*)\"");

    private static final Pattern EXIT_MAP = Pattern.compile("\"map\"\\s+\"([^\"]+)\"");
    private static final Pattern SOUNDS = Pattern.compile("\"sounds\"\\s+\"(\\d+)\"");
    private static final Pattern TRACK_FILE = Pattern.compile("track(\\d{2})\\.ogg", Pattern.CASE_INSENSITIVE);
    private static final Pattern CIN_FILE = Pattern.compile("[a-z0-9_]+\\.cin", Pattern.CASE_INSENSITIVE);

    private DataBuilder() {
    }

    /** Each game's first map, where its campaign starts (CTF has none: its maps go by name). */
    public static final Map<String, String> START_MAPS = Map.of(
            "baseq2", "base1", "xatrix", "xswamp", "rogue", "rmine1", "ctf", "q2ctf1");

    private static final Pattern PAK_FILE = Pattern.compile("pak\\d+\\.pak", Pattern.CASE_INSENSITIVE);

    /**
     * The mission packs and CTF in the original data: each of {@link Quake2Engine#GAMES} but baseq2
     * whose folder (any case) holds a numbered pak and whose engine is built.
     */
    public static List<String> mods(Path basedir) throws IOException {
        List<String> out = new ArrayList<>();
        for (String g : Quake2Engine.GAMES) {
            if (g.equals("baseq2") || !Quake2Engine.Program.available(g)) {
                continue;
            }
            Path dir = childAnyCase(basedir, g);
            if (dir == null) {
                continue;
            }
            try (Stream<Path> s = Files.list(dir)) {
                if (s.anyMatch(p -> PAK_FILE.matcher(p.getFileName().toString()).matches())) {
                    out.add(g);
                }
            }
        }
        return out;
    }

    /**
     * A fingerprint of the original data (every game's paks, loose files and cinematics, and the
     * music) and this builder: when it matches the one recorded in an output folder, that folder
     * is current.
     */
    public static String fingerprint(Path basedir) throws IOException {
        StringBuilder sb = new StringBuilder("format " + FORMAT + " core " + CORE_MAPS + "\n");
        for (Map.Entry<Integer, Path> e : new java.util.TreeMap<>(musicTracks(basedir)).entrySet()) {
            sb.append("music ").append(e.getKey()).append(' ').append(Files.size(e.getValue())).append('\n');
        }
        List<String> games = new ArrayList<>();
        games.add("baseq2");
        games.addAll(mods(basedir));
        for (String g : games) {
            sb.append("game ").append(g).append('\n');
            for (Map.Entry<String, Path> e : new java.util.TreeMap<>(cinematics(basedir, g)).entrySet()) {
                sb.append("video ").append(e.getKey()).append(' ').append(Files.size(e.getValue())).append('\n');
            }
            GameFiles files = GameFiles.load(basedir, g);
            for (Path p : files.paks()) {
                sb.append(p.getFileName()).append(' ').append(Files.size(p)).append(' ')
                        .append(Files.getLastModifiedTime(p).toMillis()).append('\n');
            }
            for (GameFiles.Source src : files.entries().values()) {
                if (src.loose != null) {
                    sb.append(src.name).append(' ').append(src.size).append('\n');
                }
            }
        }
        return sha(sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** The fingerprint recorded in an output folder, or null when there is none. */
    public static String builtFingerprint(Path out) throws IOException {
        Path f = out.resolve("fingerprint.txt");
        return Files.isRegularFile(f) ? Files.readString(f).trim() : null;
    }

    /** Builds {@code out} from the original data unless it is already current. Returns true if it built. */
    public static boolean buildIfNeeded(Path basedir, Path out, int threads, PrintLog log) throws Exception {
        String fp = fingerprint(basedir);
        if (fp.equals(builtFingerprint(out))) {
            return false;
        }
        build(basedir, fp, out, threads, log);
        return true;
    }

    /**
     * The music: {@code <basedir>/baseq2/music/trackNN.ogg} (any case; the 2023 re-release's
     * tracks, copied by scripts/import-game-data), by track number.
     */
    public static Map<Integer, Path> musicTracks(Path basedir) throws IOException {
        Map<Integer, Path> out = new HashMap<>();
        Path baseq2 = childAnyCase(basedir, "baseq2");
        Path music = baseq2 == null ? null : childAnyCase(baseq2, "music");
        if (music == null) {
            return out;
        }
        try (Stream<Path> s = Files.list(music)) {
            for (Path p : (Iterable<Path>) s::iterator) {
                Matcher m = TRACK_FILE.matcher(p.getFileName().toString());
                if (m.matches() && Files.isRegularFile(p)) {
                    out.put(Integer.parseInt(m.group(1)), p);
                }
            }
        }
        return out;
    }

    /**
     * A game's cinematics: {@code <basedir>/<game>/video/*.cin} (any case; loose files in the 3.20
     * release and the mission packs, copied by scripts/import-game-data), by lower-case name
     * ("eou1_.cin").
     */
    public static Map<String, Path> cinematics(Path basedir, String game) throws IOException {
        Map<String, Path> out = new HashMap<>();
        Path dir = childAnyCase(basedir, game);
        Path video = dir == null ? null : childAnyCase(dir, "video");
        if (video == null) {
            return out;
        }
        try (Stream<Path> s = Files.list(video)) {
            for (Path p : (Iterable<Path>) s::iterator) {
                String name = p.getFileName().toString();
                if (CIN_FILE.matcher(name).matches() && Files.isRegularFile(p)) {
                    out.put(name.toLowerCase(Locale.ROOT), p);
                }
            }
        }
        return out;
    }

    /** The cinematics a BSP's level exits play ("eou1_.cin+*bunk1$start" gives "eou1_.cin"). */
    static List<String> exitCinematics(byte[] bsp) {
        ByteBuffer b = ByteBuffer.wrap(bsp).order(ByteOrder.LITTLE_ENDIAN);
        if (bsp.length < 16 || b.getInt(0) != 0x50534249) {   // "IBSP"
            return Collections.emptyList();
        }
        int offset = b.getInt(8), length = b.getInt(12);
        if (offset < 0 || length <= 0 || offset + length > bsp.length) {
            return Collections.emptyList();
        }
        String ents = new String(bsp, offset, length, StandardCharsets.ISO_8859_1);
        List<String> out = new ArrayList<>();
        for (String block : ents.split("\\}")) {
            if (!block.contains("target_changelevel")) {
                continue;
            }
            Matcher m = EXIT_MAP.matcher(block);
            while (m.find()) {
                for (String part : m.group(1).toLowerCase(Locale.ROOT).split("\\+")) {
                    String name = part.replace("*", "");
                    if (name.endsWith(".cin") && !out.contains(name)) {
                        out.add(name);
                    }
                }
            }
        }
        return out;
    }

    private static Path childAnyCase(Path dir, String name) throws IOException {
        if (!Files.isDirectory(dir)) {
            return null;
        }
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(p -> p.getFileName().toString().equalsIgnoreCase(name) && Files.isDirectory(p))
                    .findFirst().orElse(null);
        }
    }

    /** A map's music: its worldspawn's "sounds" key, the CD track number (0: none). */
    static int cdTrack(byte[] bsp) {
        ByteBuffer b = ByteBuffer.wrap(bsp).order(ByteOrder.LITTLE_ENDIAN);
        if (bsp.length < 16 || b.getInt(0) != 0x50534249) {   // "IBSP"
            return 0;
        }
        int offset = b.getInt(8), length = b.getInt(12);     // lump 0: the entities
        if (offset < 0 || length <= 0 || offset + length > bsp.length) {
            return 0;
        }
        String ents = new String(bsp, offset, length, StandardCharsets.ISO_8859_1);
        int end = ents.indexOf('}');
        Matcher m = SOUNDS.matcher(end > 0 ? ents.substring(0, end) : ents);   // the first entity: worldspawn
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    /**
     * The re-release's track (track02.ogg to track21.ogg in baseq2/music) Yamagi plays for a mission
     * pack's CD track, as its ogg.c maps them (getMappedGOGtrack): Ground Zero's tracks follow the
     * original's, and The Reckoning's are a mix of both. 0: none.
     */
    static int mappedTrack(String game, int track) {
        if (track <= 1) {
            return 0;
        }
        if (game.equals("rogue")) {
            return track + 10;
        }
        if (!game.equals("xatrix")) {
            return track;
        }
        switch (track) {
            case 2: return 9;
            case 3: return 13;
            case 4: return 14;
            case 5: return 7;
            case 6: return 16;
            case 7: return 2;
            case 8: return 15;
            case 9: return 3;
            case 10: return 4;
            case 11: return 18;
            default: return track;
        }
    }

    /** Where progress goes. */
    public interface PrintLog {
        void println(String line);
    }

    /** One game's part of the build. */
    static final class GameBuild {
        final String game;
        final String start;
        final GameFiles files;
        /** Every file its packs hold, by name: its own, and a mission pack's copies of baseq2's */
        final Map<String, GameFiles.Source> sources = new HashMap<>();
        final List<Pack> packs = new ArrayList<>();
        final Map<String, String> packOf = new HashMap<>();   // file name -> its pack's path
        final Map<String, List<String>> mapPacks = new LinkedHashMap<>();
        final Map<String, String> mapMusic = new LinkedHashMap<>();
        final Map<String, List<String>> mapCinematics = new LinkedHashMap<>();
        final Set<Integer> tracks = new TreeSet<>();
        final Set<String> videos = new TreeSet<>();
        List<String> order;

        GameBuild(String game, String start, GameFiles files) {
            this.game = game;
            this.start = start;
            this.files = files;
        }
    }

    /** Builds every game: baseq2, then each mission pack ({@link #mods}) on top of it. */
    public static void build(Path basedir, String fingerprint, Path out, int threads, PrintLog log) throws Exception {
        long t0 = System.nanoTime();
        Map<Integer, Path> tracks = musicTracks(basedir);
        List<GameBuild> games = new ArrayList<>();
        GameBuild base = buildGame(basedir, "baseq2", GameFiles.load(basedir), null, tracks, threads, log);
        games.add(base);
        for (String g : mods(basedir)) {
            games.add(buildGame(basedir, g, GameFiles.load(basedir, g), base, tracks, threads, log));
        }

        // Write the packs into a fresh folder, then swap it in
        Path tmp = out.resolveSibling(out.getFileName() + ".building");
        deleteTree(tmp);
        List<Pack> all = new ArrayList<>();
        for (GameBuild gb : games) {
            Files.createDirectories(tmp.resolve(gb.game));
            for (Pack p : gb.packs) {
                writePack(gb.sources, p, tmp.resolve(p.path));
                p.size = Files.size(tmp.resolve(p.path));
                p.version = sha(p.files.toString().getBytes(StandardCharsets.UTF_8)).substring(0, 12) + "-" + p.size;
                log.println(String.format(Locale.ROOT, "  %-18s %-5s %-9s %5d files %6.1f MB", p.path, p.role,
                        p.map == null ? "" : p.map, p.files.size(), p.size / 1048576.0));
                all.add(p);
            }
        }

        // Music: the tracks any game's maps use, shared (baseq2/music, where Yamagi looks for every
        // game's); served as they are (already compressed)
        Set<Integer> used = new TreeSet<>();
        games.forEach(gb -> used.addAll(gb.tracks));
        long musicBytes = 0;
        if (!used.isEmpty()) {
            Files.createDirectories(tmp.resolve("baseq2/music"));
        }
        for (int t : used) {
            Pack p = new Pack(String.format(Locale.ROOT, "baseq2/music/track%02d.ogg", t), "music", null);
            Files.copy(tracks.get(t), tmp.resolve(p.path));
            p.size = Files.size(tmp.resolve(p.path));
            p.version = "t" + t + "-" + p.size;
            musicBytes += p.size;
            all.add(p);
        }
        if (!used.isEmpty()) {
            log.println(String.format(Locale.ROOT, "  music: tracks %s, %.1f MB (of %d tracks there)", used,
                    musicBytes / 1048576.0, tracks.size()));
        }

        // Cinematics: those each game's level exits play; served as they are
        int videoCount = 0;
        for (GameBuild gb : games) {
            if (gb.videos.isEmpty()) {
                continue;
            }
            Map<String, Path> videos = cinematics(basedir, gb.game);
            Files.createDirectories(tmp.resolve(gb.game + "/video"));
            long bytes = 0;
            for (String c : gb.videos) {
                Pack p = new Pack(gb.game + "/video/" + c, "cinematic", null);
                Files.copy(videos.get(c), tmp.resolve(p.path));
                p.size = Files.size(tmp.resolve(p.path));
                p.version = "c-" + p.size;
                bytes += p.size;
                all.add(p);
            }
            videoCount += gb.videos.size();
            log.println(String.format(Locale.ROOT, "  %s cinematics: %s, %.1f MB (of %d there)", gb.game, gb.videos,
                    bytes / 1048576.0, videos.size()));
        }

        Files.writeString(tmp.resolve("manifest.json"), manifest(all, games));
        Files.writeString(tmp.resolve(GAME_INFO), gameInfo(basedir, games, tracks));
        Files.writeString(tmp.resolve("fingerprint.txt"), fingerprint + "\n");
        deleteTree(out);
        Files.move(tmp, out, StandardCopyOption.ATOMIC_MOVE);
        long total = all.stream().mapToLong(p -> p.size).sum();
        long packCount = all.stream().filter(p -> p.path.endsWith(".pk3")).count();
        log.println(String.format(Locale.ROOT, "Game data built: %s; %d packs, %d music tracks and %d cinematics, %.1f MB, in %.1f s (%s)",
                games.stream().map(g -> g.game).collect(java.util.stream.Collectors.joining(", ")), packCount, used.size(), videoCount,
                total / 1048576.0, (System.nanoTime() - t0) / 1e9, out));
    }

    /**
     * One game's packs, in {@code <game>/}: a core, one per map in campaign order, the rest. A
     * mission pack ({@code base} given) also packs copies of the baseq2 files its maps open, but
     * those in baseq2's core, which its maps' lists name too: baseq2's per-map packs follow
     * baseq2's campaign, so a mission pack's map would need many of them for a few files each
     * (The Reckoning's first map: 26 packs, 76 MB). The copies cost only a browser that plays
     * both games, once.
     */
    static GameBuild buildGame(Path basedir, String game, GameFiles files, GameBuild base, Map<Integer, Path> tracks,
                               int threads, PrintLog log) throws Exception {
        List<String> maps = DataAnalyzer.maps(files.entries());
        String start = START_MAPS.getOrDefault(game, "");
        GameBuild gb = new GameBuild(game, maps.contains(start) ? start : (maps.isEmpty() ? "" : maps.get(0)), files);
        log.println(String.format(Locale.ROOT, "%s: analyzing %d maps (%d threads)", game, maps.size(), threads));
        DataAnalyzer.Result analysis = new DataAnalyzer(basedir, threads, game).analyze(maps);
        for (DataAnalyzer.Run r : analysis.maps.values()) {
            if (r.error != null) {
                log.println("  " + r.name + ": " + r.error + " (its files go in the last pack)");
            }
        }

        // Campaign order: follow the level exits from the start map, then the rest by name
        gb.order = campaignOrder(files, maps, gb.start);

        // The files this game packs: its own, and for a mission pack the baseq2 files outside
        // baseq2's core it opens (copied)
        Set<String> baseCore = base == null ? Collections.emptySet() : base.packs.get(0).files;
        java.util.function.Predicate<String> packs = f -> files.entries().containsKey(f)
                || (base != null && base.files.entries().containsKey(f) && !baseCore.contains(f));
        gb.sources.putAll(files.entries());
        if (base != null) {
            base.files.entries().forEach((f, src) -> {
                if (!files.entries().containsKey(f) && !baseCore.contains(f)) {
                    gb.sources.put(f, src);
                }
            });
        }

        // How many maps use each file
        Map<String, Integer> uses = new HashMap<>();
        for (DataAnalyzer.Run r : analysis.maps.values()) {
            synchronized (r.files) {
                for (String f : r.files) {
                    if (packs.test(f)) {
                        uses.merge(f, 1, Integer::sum);
                    }
                }
            }
        }
        Set<String> core = new TreeSet<>();
        for (String f : analysis.startup.files) {
            if (packs.test(f)) {
                core.add(f);
            }
        }
        uses.forEach((f, n) -> {
            if (n >= CORE_MAPS) {
                core.add(f);
            }
        });

        // Packs: core, one per map in order (files not yet in a pack), then everything left
        Pack corePack = new Pack(game + "/pak0.pk3", "core", null);
        corePack.files.addAll(core);
        gb.packs.add(corePack);
        core.forEach(f -> gb.packOf.put(f, corePack.path));
        for (String m : gb.order) {
            DataAnalyzer.Run r = analysis.maps.get(m);
            if (r == null || r.error != null) {
                continue;
            }
            Pack p = new Pack(game + "/pak" + gb.packs.size() + ".pk3", "map", m);
            synchronized (r.files) {
                for (String f : r.files) {
                    if (packs.test(f) && !gb.packOf.containsKey(f)) {
                        p.files.add(f);
                        gb.packOf.put(f, p.path);
                    }
                }
            }
            gb.packs.add(p);
        }
        Pack rest = new Pack(game + "/pak" + gb.packs.size() + ".pk3", "rest", null);
        for (String f : files.entries().keySet()) {
            if (!gb.packOf.containsKey(f)) {
                rest.files.add(f);
                gb.packOf.put(f, rest.path);
            }
        }
        gb.packs.add(rest);
        if (gb.packs.size() > 100) {
            throw new IOException("Too many packs for " + game + " (" + gb.packs.size() + "); the engine reads pak0..pak99");
        }

        // Each map's packs: baseq2's core (for a mission pack), then its own core and the packs
        // holding its files; baseq2's first
        for (String m : gb.order) {
            DataAnalyzer.Run r = analysis.maps.get(m);
            Set<String> need = new LinkedHashSet<>();
            if (base != null) {
                need.add(base.packs.get(0).path);
            }
            need.add(corePack.path);
            if (r == null || r.error != null) {
                need.add(rest.path);
                if (base != null) {
                    need.add(base.packs.get(base.packs.size() - 1).path);
                }
            } else {
                synchronized (r.files) {
                    for (String f : r.files) {
                        String p = gb.packOf.get(f);
                        if (p == null && base != null) {
                            p = base.packOf.get(f);
                        }
                        if (p != null) {
                            need.add(p);
                        }
                    }
                }
            }
            List<String> sorted = new ArrayList<>(need);
            sorted.sort(Comparator.comparing((String p) -> p.startsWith("baseq2/") ? 0 : 1)
                    .thenComparingInt(DataBuilder::packNumber));
            gb.mapPacks.put(m, sorted);
        }

        // Music: each map's track (its worldspawn's "sounds", mapped as Yamagi maps a mission
        // pack's), when the track is there
        for (String m : gb.order) {
            int t = mappedTrack(game, cdTrack(files.entries().get("maps/" + m + ".bsp").read()));
            if (tracks.containsKey(t)) {
                gb.mapMusic.put(m, String.format(Locale.ROOT, "baseq2/music/track%02d.ogg", t));
                gb.tracks.add(t);
            }
        }

        // Cinematics: those the maps' level exits play, when they are there
        Map<String, Path> videos = cinematics(basedir, game);
        for (String m : gb.order) {
            for (String c : exitCinematics(files.entries().get("maps/" + m + ".bsp").read())) {
                if (videos.containsKey(c)) {
                    gb.mapCinematics.computeIfAbsent(m, k -> new ArrayList<>()).add(game + "/video/" + c);
                    gb.videos.add(c);
                }
            }
        }
        return gb;
    }

    /** A pack being built. */
    static final class Pack {
        final String path;
        final String role;
        final String map;
        final Set<String> files = new TreeSet<>();
        long size;
        String version;

        Pack(String path, String role, String map) {
            this.path = path;
            this.role = role;
            this.map = map;
        }
    }

    private static int packNumber(String path) {
        return Integer.parseInt(path.replaceAll(".*pak(\\d+)\\.pk3$", "$1"));
    }

    private static void writePack(Map<String, GameFiles.Source> files, Pack p, Path file) throws IOException {
        try (OutputStream os = Files.newOutputStream(file); ZipOutputStream zip = new ZipOutputStream(os)) {
            zip.setLevel(Deflater.BEST_COMPRESSION);
            for (String name : p.files) {
                byte[] data = files.get(name).read();
                ZipEntry e = new ZipEntry(name);
                e.setTime(0);   // reproducible output
                zip.putNextEntry(e);
                zip.write(data);
                zip.closeEntry();
            }
        }
    }

    /** Maps in the order a player meets them: breadth first along level exits from the start map. */
    static List<String> campaignOrder(GameFiles files, List<String> maps, String startMap) throws IOException {
        Map<String, List<String>> exits = new HashMap<>();
        for (String m : maps) {
            exits.put(m, levelExits(files.entries().get("maps/" + m + ".bsp").read(), maps));
        }
        List<String> order = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        String start = maps.contains(startMap) ? startMap : (maps.isEmpty() ? null : maps.get(0));
        if (start != null) {
            queue.add(start);
            seen.add(start);
        }
        while (!queue.isEmpty()) {
            String m = queue.poll();
            order.add(m);
            for (String next : exits.getOrDefault(m, Collections.emptyList())) {
                if (seen.add(next)) {
                    queue.add(next);
                }
            }
        }
        for (String m : maps) {
            if (!seen.contains(m)) {
                order.add(m);
            }
        }
        return order;
    }

    /** The maps a BSP's {@code target_changelevel} entities lead to ("*base2$spawn" gives "base2"). */
    static List<String> levelExits(byte[] bsp, List<String> maps) {
        ByteBuffer b = ByteBuffer.wrap(bsp).order(ByteOrder.LITTLE_ENDIAN);
        if (bsp.length < 16 || b.getInt(0) != 0x50534249) {   // "IBSP"
            return Collections.emptyList();
        }
        int offset = b.getInt(8), length = b.getInt(12);     // lump 0: the entities
        if (offset < 0 || length <= 0 || offset + length > bsp.length) {
            return Collections.emptyList();
        }
        String ents = new String(bsp, offset, length, StandardCharsets.ISO_8859_1);
        List<String> out = new ArrayList<>();
        for (String block : ents.split("\\}")) {
            if (!block.contains("target_changelevel")) {
                continue;
            }
            Matcher m = EXIT_MAP.matcher(block);
            while (m.find()) {
                String v = m.group(1).toLowerCase(Locale.ROOT);
                for (String part : v.split("\\+")) {    // "victory.pcx+base1" style sequences
                    String name = part.replace("*", "");
                    int dollar = name.indexOf('$');
                    if (dollar >= 0) {
                        name = name.substring(0, dollar);
                    }
                    if (maps.contains(name) && !out.contains(name)) {
                        out.add(name);
                    }
                }
            }
        }
        return out;
    }

    /**
     * The manifest: every file served, with its game; baseq2's maps, music, cinematics and campaign
     * order at the top, and each mission pack's under "games".
     */
    private static String manifest(List<Pack> all, List<GameBuild> games) {
        StringBuilder sb = new StringBuilder();
        String version = sha(all.stream().map(p -> p.path + "=" + p.version).reduce("", String::concat)
                .getBytes(StandardCharsets.UTF_8)).substring(0, 16);
        sb.append("{\"version\":\"").append(version).append("\",\"start\":\"").append(games.get(0).start).append("\",\n\"files\":[");
        boolean first = true;
        for (Pack p : all) {
            sb.append(first ? "\n" : ",\n").append("{\"path\":\"").append(p.path).append("\",\"size\":").append(p.size)
                    .append(",\"version\":\"").append(p.version).append("\",\"role\":\"").append(p.role)
                    .append("\",\"game\":\"").append(p.path.substring(0, p.path.indexOf('/'))).append('"');
            if (p.map != null) {
                sb.append(",\"map\":\"").append(p.map).append('"');
            }
            sb.append('}');
            first = false;
        }
        sb.append("\n],\n");
        gameManifest(sb, games.get(0));
        sb.append(",\n\"games\":{");
        for (int i = 1; i < games.size(); i++) {
            sb.append(i == 1 ? "\n" : ",\n").append('"').append(games.get(i).game).append("\":{\"start\":\"")
                    .append(games.get(i).start).append("\",\n");
            gameManifest(sb, games.get(i));
            sb.append('}');
        }
        return sb.append("\n}}\n").toString();
    }

    /**
     * {@value #GAME_INFO}: GAME.music and GAME.movies, the bytes a browser playing that game fetches
     * for them; GAME.maps, its maps in campaign order; GAME.title.MAP, a map's title (its
     * worldspawn's "message").
     */
    private static String gameInfo(Path basedir, List<GameBuild> games, Map<Integer, Path> tracks) throws IOException {
        java.util.Properties p = new java.util.Properties();
        for (GameBuild gb : games) {
            long music = 0, movies = 0;
            for (int t : gb.tracks) {
                music += Files.size(tracks.get(t));
            }
            Map<String, Path> videos = cinematics(basedir, gb.game);
            for (String c : gb.videos) {
                movies += Files.size(videos.get(c));
            }
            p.setProperty(gb.game + ".music", Long.toString(music));
            p.setProperty(gb.game + ".movies", Long.toString(movies));
            p.setProperty(gb.game + ".maps", String.join(",", gb.order));
            for (String m : gb.order) {
                String title = mapTitle(gb.files.entries().get("maps/" + m + ".bsp").read());
                if (!title.isEmpty()) {
                    p.setProperty(gb.game + ".title." + m, title);
                }
            }
        }
        java.io.StringWriter w = new java.io.StringWriter();
        p.store(w, "Each game's music and movies in bytes, maps and their titles (DataBuilder)");
        return w.toString().replaceFirst("(?m)^#[A-Z][a-z]{2} .*\\R", "");   // no date: reproducible
    }

    /** A map's title: its worldspawn's "message", on one line ("" without one). */
    static String mapTitle(byte[] bsp) {
        ByteBuffer b = ByteBuffer.wrap(bsp).order(ByteOrder.LITTLE_ENDIAN);
        if (bsp.length < 16 || b.getInt(0) != 0x50534249) {   // "IBSP"
            return "";
        }
        int offset = b.getInt(8), length = b.getInt(12);
        if (offset < 0 || length <= 0 || offset + length > bsp.length) {
            return "";
        }
        String ents = new String(bsp, offset, length, StandardCharsets.ISO_8859_1);
        int end = ents.indexOf('}');
        Matcher m = MESSAGE.matcher(end > 0 ? ents.substring(0, end) : ents);
        if (!m.find()) {
            return "";
        }
        // Some titles carry line breaks ("\n") or high-bit (colored) characters
        String t = m.group(1).replace("\\n", " ").replaceAll("[\\x00-\\x1f]", " ");
        StringBuilder out = new StringBuilder();
        for (char c : t.toCharArray()) {
            out.append((char) (c & 0x7f));
        }
        return out.toString().replaceAll("\\s+", " ").trim();
    }

    /** A game's "maps", "music", "cinematics" and "order". */
    private static void gameManifest(StringBuilder sb, GameBuild gb) {
        sb.append("\"maps\":{");
        boolean first = true;
        for (Map.Entry<String, List<String>> e : gb.mapPacks.entrySet()) {
            sb.append(first ? "\n" : ",\n").append('"').append(e.getKey()).append("\":[");
            for (int i = 0; i < e.getValue().size(); i++) {
                sb.append(i == 0 ? "" : ",").append('"').append(e.getValue().get(i)).append('"');
            }
            sb.append(']');
            first = false;
        }
        sb.append("\n},\n\"music\":{");
        first = true;
        for (Map.Entry<String, String> e : gb.mapMusic.entrySet()) {
            sb.append(first ? "\n" : ",\n").append('"').append(e.getKey()).append("\":\"").append(e.getValue()).append('"');
            first = false;
        }
        sb.append("\n},\n\"cinematics\":{");
        first = true;
        for (Map.Entry<String, List<String>> e : gb.mapCinematics.entrySet()) {
            sb.append(first ? "\n" : ",\n").append('"').append(e.getKey()).append("\":[");
            for (int i = 0; i < e.getValue().size(); i++) {
                sb.append(i == 0 ? "" : ",").append('"').append(e.getValue().get(i)).append('"');
            }
            sb.append(']');
            first = false;
        }
        sb.append("\n},\n\"order\":[");
        for (int i = 0; i < gb.order.size(); i++) {
            sb.append(i == 0 ? "" : ",").append('"').append(gb.order.get(i)).append('"');
        }
        sb.append(']');
    }

    private static String sha(byte[] data) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder hex = new StringBuilder();
            for (byte x : d) {
                hex.append(String.format(Locale.ROOT, "%02x", x));
            }
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : (Iterable<Path>) s.sorted(Collections.reverseOrder())::iterator) {
                Files.delete(p);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        Path basedir = Path.of("../assets/quake2-data");
        Path out = Path.of("target/game-data");
        int threads = Math.max(1, Runtime.getRuntime().availableProcessors() / 2);
        boolean force = false;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--basedir": basedir = Path.of(args[++i]); break;
                case "--out": out = Path.of(args[++i]); break;
                case "--threads": threads = Integer.parseInt(args[++i]); break;
                case "--force": force = true; break;
                default: throw new IllegalArgumentException("unknown option " + args[i]);
            }
        }
        if (force) {
            build(basedir, fingerprint(basedir), out, threads, System.out::println);
        } else if (!buildIfNeeded(basedir, out, threads, System.out::println)) {
            System.out.println("Game data in " + out + " is current");
        }
    }
}
