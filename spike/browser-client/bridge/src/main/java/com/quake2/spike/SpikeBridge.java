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

package com.quake2.spike;

import com.quake2.headless.DataBuilder;
import com.quake2.headless.DataMetrics;
import com.quake2.headless.GameServer;
import com.quake2.headless.GameServers;
import com.quake2.headless.Quake2Engine;
import com.sun.net.httpserver.HttpServer;
import org.java_websocket.WebSocket;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * M1's stand-alone harness (no gateway): Quake II's game servers run in the JVM (Chicory), and
 * browser clients (client/build/web) connect over WebSockets, one per page, each message one Quake
 * II packet. Single-player by default: each player's session (a browser tab, ?session= on the
 * WebSocket) gets a game server of its own ({@link GameServers}), kept while idle so a page reload
 * continues the game. Also serves the page and the game data. Prints each game's CPU and traffic
 * every few seconds; GET /metrics gives them as JSON with the game data's transfer metrics
 * ({@link DataMetrics}), which are also logged to a JSON lines file.
 *
 * <pre>
 * java -cp "target/classes;target/lib/*" com.quake2.spike.SpikeBridge [options] [-- server args]
 *   --basedir PATH   the original game data, holding baseq2/ (default ../../../assets/quake2-data);
 *                    repacked into target/game-data when it changes (DataBuilder)
 *   --web PATH       the built page (default ../build/web)
 *   --http PORT      page server (default 8099)
 *   --ws PORT        WebSocket bridge (default 27960)
 *   --map NAME       map a new game starts on (default: the game's first, base1)
 *   --game NAME      the game: baseq2 (default), or a mission pack, xatrix or rogue (open the
 *                    page with +set&game&NAME in its query)
 *   --coop           one shared co-op game for every page, instead of single-player per session
 *   --max-games N    games at once (default 8)
 *   --idle SECONDS   how long a game with no page connected is kept (default 600)
 *   --stats SECONDS  how often to print measurements (default 5)
 *   --at SECONDS CMD a server console command for the first session's game, that many seconds
 *                    after it connects (for tests, e.g. --at 15 "gamemap city3"); may be repeated
 *   --metrics-log PATH  the transfer metrics log (default target/metrics/metrics.jsonl)
 * </pre>
 * Then open http://localhost:8099/?+connect&10.0.0.1
 */
public final class SpikeBridge {

    private static final Pattern SESSION = Pattern.compile("(?:^|&)session=([A-Za-z0-9_-]{1,64})");

    private Path basedir = Path.of("../../../assets/quake2-data");
    private Path web = Path.of("../build/web");
    /** The built game data (DataBuilder): the servers run from it and browsers download it. */
    private Path gameData = Path.of("target/game-data");
    private Path metricsLog = Path.of("target/metrics/metrics.jsonl");
    private DataMetrics metrics;
    private GameServers games;
    /** The games' latest measurements, as JSON (printStats) */
    private volatile String gamesJson = "{}";
    private int httpPort = 8099, wsPort = 27960, statsSeconds = 5, maxGames = 8, idleSeconds = 600;
    private String map;
    private String game = "baseq2";
    private GameServer.Mode mode = GameServer.Mode.SINGLE;
    private final List<String> serverArgs = new ArrayList<>();
    private final java.util.TreeMap<Double, String> timed = new java.util.TreeMap<>();
    /** The first session to connect, and when: the --at commands go to its game */
    private volatile String firstSession;
    private volatile long firstSessionNanos;

    public static void main(String[] args) throws Exception {
        SpikeBridge b = new SpikeBridge();
        b.parse(args);
        b.run();
    }

    private void run() throws Exception {
        // The game data: the original paks repacked for the browser (once; checked at each start)
        if (!DataBuilder.buildIfNeeded(basedir, gameData, Math.max(1, Runtime.getRuntime().availableProcessors() / 2),
                System.out::println)) {
            System.out.println("Game data in " + gameData + " is current");
        }
        metrics = new DataMetrics(metricsLog);
        System.out.println("Metrics: http://localhost:" + httpPort + "/metrics, logged to " + metricsLog);
        if (map == null) {
            map = DataBuilder.START_MAPS.getOrDefault(game, "base1");
        }
        games = new GameServers(Quake2Engine.Program.fromClasspath(game, true), gameData, Path.of("target/games"), mode, map, maxGames, idleSeconds,
                serverArgs, System.out);
        System.out.println((mode == GameServer.Mode.SINGLE ? "Single-player, a game per session" : "One co-op game")
                + "; up to " + maxGames + " games, kept " + idleSeconds + " s while idle");
        startHttp();
        startWebSocket();
        loop();
    }

    private void startHttp() throws IOException {
        Path root = web.toAbsolutePath().normalize();
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", httpPort), 0);
        http.createContext("/", ex -> {
            String p = ex.getRequestURI().getPath();
            Path f = root.resolve(p.equals("/") ? "index.html" : p.substring(1)).normalize();
            if (!f.startsWith(root) || !Files.isRegularFile(f)) {
                ex.sendResponseHeaders(404, -1);
                ex.close();
                return;
            }
            String name = f.getFileName().toString();
            String type = name.endsWith(".wasm") ? "application/wasm"
                    : name.endsWith(".js") ? "text/javascript"
                    : name.endsWith(".html") ? "text/html; charset=utf-8"
                    : name.endsWith(".json") ? "application/json"
                    : "application/octet-stream";
            ex.getResponseHeaders().set("Content-Type", type);
            ex.getResponseHeaders().set("Cache-Control", "no-cache");
            ex.sendResponseHeaders(200, Files.size(f));
            try (OutputStream out = ex.getResponseBody()) {
                Files.copy(f, out);
            }
        });
        startData(http);
        http.createContext("/metrics", ex -> {
            try {
                byte[] json = ("{\"games\":" + gamesJson + ",\"data\":" + metrics.json(true) + "}")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "application/json");
                ex.getResponseHeaders().set("Cache-Control", "no-store");
                ex.sendResponseHeaders(200, json.length);
                try (OutputStream out = ex.getResponseBody()) {
                    out.write(json);
                }
            } finally {
                ex.close();
            }
        });
        http.start();
        System.out.println("Page: http://localhost:" + httpPort + "/?+connect&10.0.0.1");
    }

    /**
     * The game data for the browser client (client/q2data.js), served as built by DataBuilder:
     * /data/manifest.json, the packs (already compressed, sent as they are), and
     * /data/session.json?session=ID with the map that session's game is on, /data/saves.json?session=ID
     * with its saves. The browser posts its metrics to
     * /data/metrics. /data/probe?bytes=N sends N bytes that don't compress (up to 4 MB), for the
     * browser check's round trip and speed test.
     */
    private void startData(HttpServer http) {
        Path root = gameData.toAbsolutePath().normalize();
        byte[] probe = new byte[4 * 1048576];
        new java.util.Random(1).nextBytes(probe);
        java.util.regex.Pattern eventField = java.util.regex.Pattern.compile("\"event\":\"([a-z-]+)\"");
        http.createContext("/data/", ex -> {
            try {
                String p = ex.getRequestURI().getPath().substring("/data/".length());
                ex.getResponseHeaders().set("Cache-Control", "no-cache");
                if (p.equals("probe")) {
                    String q = ex.getRequestURI().getQuery();
                    java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?:^|&)bytes=(\\d{1,8})").matcher(q == null ? "" : q);
                    int n = m.find() ? Math.min(probe.length, Integer.parseInt(m.group(1))) : 0;
                    ex.getResponseHeaders().set("Cache-Control", "no-store");
                    ex.getResponseHeaders().set("Content-Type", "application/octet-stream");
                    ex.sendResponseHeaders(200, n == 0 ? -1 : n);
                    if (n > 0) {
                        try (OutputStream out = ex.getResponseBody()) {
                            out.write(probe, 0, n);
                        }
                    }
                    return;
                }
                if (p.equals("metrics") && ex.getRequestMethod().equals("POST")) {
                    byte[] body = ex.getRequestBody().readNBytes(DataMetrics.MAX_REPORT_BYTES + 1);
                    String json = new String(body, java.nio.charset.StandardCharsets.UTF_8);
                    boolean ok = metrics.clientReport(json, ex.getRemoteAddress().getAddress().getHostAddress());
                    java.util.regex.Matcher m = eventField.matcher(json);
                    System.out.println("metrics: " + (ok ? "" : "refused ") + (m.find() ? m.group(1) : "?")
                            + " report (" + body.length + " bytes)");
                    ex.sendResponseHeaders(ok ? 204 : 400, -1);
                    return;
                }
                if (p.equals("saves.json")) {
                    GameServer g = games.find(session(ex.getRequestURI()));
                    byte[] json = (g != null ? g.savesJson() : "{\"saves\":{}}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    ex.getResponseHeaders().set("Content-Type", "application/json");
                    ex.sendResponseHeaders(200, json.length);
                    try (OutputStream out = ex.getResponseBody()) {
                        out.write(json);
                    }
                    return;
                }
                if (p.equals("session.json")) {
                    GameServer g = games.find(session(ex.getRequestURI()));
                    String m = g != null && !g.map().isEmpty() ? g.map() : map;
                    byte[] json = ("{\"map\":\"" + m + "\",\"game\":\"" + game + "\"}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    ex.getResponseHeaders().set("Content-Type", "application/json");
                    ex.sendResponseHeaders(200, json.length);
                    try (OutputStream out = ex.getResponseBody()) {
                        out.write(json);
                    }
                    return;
                }
                Path f = root.resolve(p).normalize();
                boolean allowed = p.equals("manifest.json") || p.matches("baseq2/pak\\d+\\.pk3")
                        || p.matches("(xatrix|rogue|ctf)/pak\\d+\\.pk3")
                        || p.matches("baseq2/music/track\\d{2}\\.ogg") || p.matches("(baseq2|xatrix|rogue)/video/[a-z0-9_]{1,32}\\.cin");
                if (!allowed || !f.startsWith(root) || !Files.isRegularFile(f)) {
                    ex.sendResponseHeaders(404, -1);
                    return;
                }
                ex.getResponseHeaders().set("Content-Type", p.endsWith(".json") ? "application/json" : "application/octet-stream");
                long n = Files.size(f);
                ex.sendResponseHeaders(200, n);
                try (OutputStream out = ex.getResponseBody()) {
                    if (p.endsWith(".pk3") || p.endsWith(".ogg") || p.endsWith(".cin")) {
                        metrics.serve(f, p, out);
                    } else {
                        Files.copy(f, out);
                    }
                }
                if (p.endsWith(".pk3")) {
                    System.out.printf(Locale.ROOT, "served %s: %.1f MB%n", p, n / 1048576.0);
                }
            } finally {
                ex.close();
            }
        });
    }

    /** The session id in a request's query (?session=ID), or null */
    private static String session(URI uri) {
        String q = uri.getRawQuery();
        Matcher m = SESSION.matcher(q == null ? "" : q);
        return m.find() ? m.group(1) : null;
    }

    private void startWebSocket() {
        WebSocketServer ws = new WebSocketServer(new InetSocketAddress("127.0.0.1", wsPort)) {
            @Override
            public void onOpen(WebSocket conn, ClientHandshake handshake) {
                String id = session(URI.create(handshake.getResourceDescriptor()));
                if (id == null) {
                    id = UUID.randomUUID().toString().substring(0, 8);   // a page without a session: a game of its own
                }
                try {
                    GameServer g = games.join(id);
                    Matcher r = Pattern.compile("(?:^|[?&])renderer=(gles3|soft)").matcher(handshake.getResourceDescriptor());
                    GameServer.Link link = g.attach(new GameServer.Sink() {
                        @Override
                        public void send(byte[] packet) {
                            conn.send(packet);
                        }

                        @Override
                        public void close(String reason) {
                            conn.close(1000, reason);
                        }
                    }, r.find() ? r.group(1) : "");
                    if (link == null) {   // a co-op game's addresses are used up, or it is ending
                        System.out.println("session " + id + ": refused, the game takes no more pages");
                        conn.close(1008, "This game takes no more pages");
                        return;
                    }
                    conn.setAttachment(link);
                    if (firstSession == null) {
                        firstSession = id;
                        firstSessionNanos = System.nanoTime();
                    }
                    System.out.println("session " + id + ": page connected from " + conn.getRemoteSocketAddress()
                            + " as " + link.address() + " to game " + g.id());
                } catch (GameServers.FullException e) {
                    System.out.println("session " + id + ": refused, " + e.getMessage());
                    conn.close(1013, e.getMessage());
                } catch (IOException e) {
                    System.out.println("session " + id + ": could not start a game: " + e);
                    conn.close(1011, "could not start a game");
                }
            }

            @Override
            public void onClose(WebSocket conn, int code, String reason, boolean remote) {
                GameServer.Link link = conn.getAttachment();
                if (link != null) {
                    link.close();
                    System.out.println("page " + link.address() + " closed (" + code + ")");
                }
            }

            @Override
            public void onMessage(WebSocket conn, String message) {
                if (message.startsWith("ping:")) {   // the play page's round trip
                    conn.send("pong:" + message.substring(5));
                }
            }

            @Override
            public void onMessage(WebSocket conn, ByteBuffer message) {
                GameServer.Link link = conn.getAttachment();
                if (link == null) {
                    return;
                }
                byte[] data = new byte[message.remaining()];
                message.get(data);
                link.fromClient(data);
            }

            @Override
            public void onError(WebSocket conn, Exception ex) {
                System.out.println("WebSocket error: " + ex);
            }

            @Override
            public void onStart() {
                System.out.println("WebSocket bridge: ws://localhost:" + wsPort + "/");
            }
        };
        ws.setTcpNoDelay(true);
        ws.setReuseAddr(true);
        ws.start();
    }

    /** The bridge's own loop: timed test commands, and the measurements every few seconds. */
    private void loop() throws InterruptedException {
        while (true) {
            Thread.sleep(statsSeconds * 1000L);
            while (!timed.isEmpty() && firstSession != null
                    && (System.nanoTime() - firstSessionNanos) / 1e9 >= timed.firstKey()) {
                String cmd = timed.pollFirstEntry().getValue();
                GameServer g = games.find(firstSession);
                if (g != null) {
                    System.out.println("game " + g.id() + " command: " + cmd);
                    g.command(cmd);
                }
            }
            gamesJson = games.json();
            System.out.println("games: " + gamesJson + String.format(Locale.ROOT, " (downloads now: %d)", metrics.inProgress()));
        }
    }

    private void parse(String[] args) {
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--basedir": basedir = Path.of(args[++i]); break;
                case "--web": web = Path.of(args[++i]); break;
                case "--http": httpPort = Integer.parseInt(args[++i]); break;
                case "--ws": wsPort = Integer.parseInt(args[++i]); break;
                case "--map": map = args[++i]; break;
                case "--game": game = args[++i]; break;
                case "--coop": mode = GameServer.Mode.COOP; break;
                case "--max-games": maxGames = Integer.parseInt(args[++i]); break;
                case "--idle": idleSeconds = Integer.parseInt(args[++i]); break;
                case "--stats": statsSeconds = Integer.parseInt(args[++i]); break;
                case "--metrics-log": metricsLog = Path.of(args[++i]); break;
                case "--at": timed.put(Double.parseDouble(args[++i]), args[++i]); break;
                case "--":
                    serverArgs.addAll(List.of(args).subList(i + 1, args.length));
                    i = args.length;
                    break;
                default:
                    throw new IllegalArgumentException("unknown option " + args[i]);
            }
        }
    }
}
