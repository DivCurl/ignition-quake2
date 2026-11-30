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

import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Load test of a gateway: players as browsers would be, without browsers. Each one starts a game
 * from the start page's endpoint (with its own browser cookie, and the play password when one is
 * set), opens the game's WebSocket, and plays it with a headless Quake II client (this engine at
 * 320x240) whose packets go over that WebSocket: walking, turning and firing, so its game server
 * does a player's work. Meanwhile the gateway's health (/system/quake2/health) is sampled: the
 * gateway's CPU and heap, each game's CPU, memory and traffic.
 *
 * <pre>
 * java -cp "target/classes;target/lib/*" com.quake2.headless.LoadTest --gateway http://127.0.0.1:18090
 *      [--players N] [--seconds S] [--stagger S] [--data PATH] [--play-password PW]
 * </pre>
 * --data is the game data the clients read (the original paks, default ../assets/quake2-data). The
 * clients run on this machine: about a tenth of a core each.
 */
public final class LoadTest {

    private static final Pattern GAME = Pattern.compile(
            "\\{\"id\":\"(\\w+)\"[^\\[]*?\"paused\":(\\w+),\"cpuPercent\":([\\d.]+),\"memoryMB\":(\\d+)"
                    + "[^\\[]*?\"maxGapMs\":(\\d+),\"stalls\":(\\d+),\"clients\":\\[([^\\]]*)\\]");
    private static final Pattern CLIENT = Pattern.compile("\"downKBs\":([\\d.]+),\"upKBs\":([\\d.]+)");

    private final String base;
    private final Path data;
    private final String playPassword;
    private final Quake2Engine.Program program;
    private final AtomicInteger inGame = new AtomicInteger(), failed = new AtomicInteger();
    private final List<String> gameIds = new ArrayList<>();
    private volatile boolean running = true;

    private LoadTest(String gateway, Path data, String playPassword) throws Exception {
        this.base = gateway.replaceAll("/+$", "") + "/system/quake2";
        this.data = data;
        this.playPassword = playPassword;
        this.program = Quake2Engine.Program.fromClasspath(true);
    }

    /** One player: a browser's cookies, its game, its WebSocket and a headless client. */
    private final class Player implements Runnable {
        final int n;
        final CountDownLatch done;
        final ConcurrentLinkedQueue<byte[]> fromServer = new ConcurrentLinkedQueue<>();
        final AtomicLong up = new AtomicLong(), down = new AtomicLong();
        volatile WebSocket ws;
        CompletableFuture<WebSocket> sending = null;

        Player(int n, CountDownLatch done) {
            this.n = n;
            this.done = done;
        }

        @Override
        public void run() {
            try {
                play();
            } catch (Exception e) {
                failed.incrementAndGet();
                System.out.println("player " + n + ": " + e);
            } finally {
                done.countDown();
            }
        }

        private void play() throws Exception {
            CookieManager cookies = new CookieManager();
            HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).connectTimeout(Duration.ofSeconds(10)).build();
            http.send(HttpRequest.newBuilder(URI.create(base)).build(), HttpResponse.BodyHandlers.discarding());
            if (playPassword != null) {
                post(http, "auth", "password=" + java.net.URLEncoder.encode(playPassword, java.nio.charset.StandardCharsets.UTF_8));
            }
            String r = post(http, "start", "game=baseq2&skill=1&name=bot" + n);
            Matcher m = Pattern.compile("\"game\":\"(\\w+)\"").matcher(r);
            if (!m.find()) {
                throw new IllegalStateException("no game: " + r);
            }
            String game = m.group(1);
            synchronized (gameIds) {
                gameIds.add(game);
            }
            String cookie = cookies.getCookieStore().getCookies().stream().map(c -> c.getName() + "=" + c.getValue())
                    .collect(Collectors.joining("; "));
            String wsUrl = base.replaceFirst("^http", "ws").replace("/system/quake2", "/system/quake2-ws")
                    + "?session=" + game + "&renderer=soft";
            ws = HttpClient.newHttpClient().newWebSocketBuilder().header("Cookie", cookie)
                    .buildAsync(URI.create(wsUrl), new WebSocket.Listener() {
                        private final java.io.ByteArrayOutputStream partial = new java.io.ByteArrayOutputStream();

                        @Override
                        public CompletionStage<?> onBinary(WebSocket w, ByteBuffer d, boolean last) {
                            byte[] b = new byte[d.remaining()];
                            d.get(b);
                            partial.write(b, 0, b.length);
                            if (last) {
                                byte[] p = partial.toByteArray();
                                partial.reset();
                                fromServer.add(p);
                                down.addAndGet(p.length);
                            }
                            w.request(1);
                            return null;
                        }
                    }).get(15, java.util.concurrent.TimeUnit.SECONDS);

            Quake2Engine.Config cfg = new Quake2Engine.Config();
            cfg.basedir = data;
            cfg.width = 320;
            cfg.height = 240;
            cfg.args.addAll(List.of("+set", "name", "bot" + n, "+connect", "10.0.0.1"));
            cfg.net = new Quake2Net() {
                @Override
                public void send(int sock, int ip, int port, byte[] packet) {
                    up.addAndGet(packet.length);
                    synchronized (Player.this) {   // one send at a time, in order
                        CompletableFuture<WebSocket> prev = sending;
                        sending = (prev == null ? CompletableFuture.completedFuture(ws) : prev)
                                .thenCompose(w -> w.sendBinary(ByteBuffer.wrap(packet), true));
                    }
                }

                @Override
                public Packet receive(int sock) {
                    byte[] p = sock == NS_CLIENT ? fromServer.poll() : null;
                    return p == null ? null : new Packet(GameServer.SERVER_IP, GameServer.SERVER_PORT, p);
                }
            };
            try (Quake2Engine engine = new Quake2Engine(program, cfg)) {
                boolean counted = false;
                long t0 = System.nanoTime();
                String[][] moves = {{"+forward", "-forward"}, {"+right", "-right"}, {"+attack", "-attack"}};
                int step = 0;
                while (running) {
                    long f0 = System.nanoTime();
                    engine.frame();
                    if (!counted && engine.clientState() == 4) {
                        counted = true;
                        inGame.incrementAndGet();
                        System.out.printf(Locale.ROOT, "player %d in the game after %.1f s%n", n, (System.nanoTime() - t0) / 1e9);
                    }
                    // Walk, turn and fire in turn, a second each
                    long s = (System.nanoTime() - t0) / 1_000_000_000L;
                    if (counted && s != step) {
                        engine.command(moves[(int) (step % 3)][1]);
                        step = (int) s;
                        engine.command(moves[(int) (step % 3)][0]);
                    }
                    long sleep = 33_000_000L - (System.nanoTime() - f0);   // about 30 frames a second
                    if (sleep > 0) {
                        Thread.sleep(sleep / 1_000_000L, (int) (sleep % 1_000_000L));
                    }
                }
            } finally {
                ws.sendClose(WebSocket.NORMAL_CLOSURE, "done");
            }
        }
    }

    private String post(HttpClient http, String path, String form) throws Exception {
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(base + "/" + path))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString());
        return r.body();
    }

    private void run(int players, int seconds, double stagger) throws Exception {
        CountDownLatch done = new CountDownLatch(players);
        System.out.printf(Locale.ROOT, "%d players on %s for %d s (one every %.1f s)%n", players, base, seconds, stagger);
        for (int i = 1; i <= players; i++) {
            Thread t = new Thread(new Player(i, done), "bot-" + i);
            t.setDaemon(true);
            t.start();
            Thread.sleep((long) (stagger * 1000));
        }
        // Sample the gateway's health while they play
        HttpClient http = HttpClient.newHttpClient();
        // gateway cpu, heap MB, games cpu sum, games, mem MB sum, down KB/s, up KB/s, GC count, GC ms,
        // the longest gap in any game's loop, stalls in all
        List<double[]> samples = new ArrayList<>();
        long end = System.nanoTime() + seconds * 1_000_000_000L;
        while (System.nanoTime() < end) {
            Thread.sleep(5000);
            String h = http.send(HttpRequest.newBuilder(URI.create(base + "/health")).build(),
                    HttpResponse.BodyHandlers.ofString()).body();
            double cpu = num(h, "\"processCpuPercent\":([\\d.-]+)"), heap = num(h, "\"heapUsedMB\":(\\d+)");
            double gcCount = num(h, "\"gcCount\":(\\d+)"), gcMs = num(h, "\"gcMs\":(\\d+)");
            double gamesCpu = 0, mem = 0, downKBs = 0, upKBs = 0, maxGap = 0, stalls = 0;
            int n = 0;
            Matcher g = GAME.matcher(h);
            while (g.find()) {
                synchronized (gameIds) {
                    if (!gameIds.contains(g.group(1))) {
                        continue;
                    }
                }
                n++;
                gamesCpu += Double.parseDouble(g.group(3));
                mem += Double.parseDouble(g.group(4));
                maxGap = Math.max(maxGap, Double.parseDouble(g.group(5)));
                stalls += Double.parseDouble(g.group(6));
                Matcher c = CLIENT.matcher(g.group(7));
                while (c.find()) {
                    downKBs += Double.parseDouble(c.group(1));
                    upKBs += Double.parseDouble(c.group(2));
                }
            }
            samples.add(new double[] {cpu, heap, gamesCpu, n, mem, downKBs, upKBs, gcCount, gcMs, maxGap, stalls});
            System.out.printf(Locale.ROOT, "  in game %d/%d; gateway CPU %.0f%% of the machine, heap %.0f MB; "
                            + "%d games: %.1f%% of a core in all, %.0f MB, %.1f / %.1f KB/s to / from the players; "
                            + "longest loop gap %.0f ms%n",
                    inGame.get(), players, cpu, heap, n, gamesCpu, mem, downKBs, upKBs, maxGap);
        }
        running = false;
        done.await(30, java.util.concurrent.TimeUnit.SECONDS);

        // The second half of the run: everyone in and playing
        List<double[]> steady = samples.subList(samples.size() / 2, samples.size());
        double[] avg = new double[7];
        for (double[] s : steady) {
            for (int i = 0; i < 7; i++) {
                avg[i] += s[i] / steady.size();
            }
        }
        double games = Math.max(1, avg[3]);
        System.out.printf(Locale.ROOT, "%nResult (the run's second half): %d of %d players in the game, %d failed%n",
                inGame.get(), players, failed.get());
        System.out.printf(Locale.ROOT, "  per game: %.2f%% of a core, %.0f MB, %.2f / %.2f KB/s to / from its player%n",
                avg[2] / games, avg[4] / games, avg[5] / games, avg[6] / games);
        System.out.printf(Locale.ROOT, "  all games: %.1f%% of a core; gateway process %.0f%% of the machine (%d cores), heap %.0f MB%n",
                avg[2], avg[0], Runtime.getRuntime().availableProcessors(), avg[1]);
        // Garbage collection and stalls over the second half
        double[] first = steady.get(0), last = steady.get(steady.size() - 1);
        double seconds2 = Math.max(1, (steady.size() - 1) * 5.0);
        double gcN = last[7] - first[7], gcMs = last[8] - first[8], stallsN = last[10] - first[10];
        double maxGap = 0;
        for (double[] s : steady) {
            maxGap = Math.max(maxGap, s[9]);
        }
        System.out.printf(Locale.ROOT, "  garbage collection: %.0f collections, %.0f ms in all (%.1f ms each, %.2f per second)%n",
                gcN, gcMs, gcN > 0 ? gcMs / gcN : 0, gcN / seconds2);
        System.out.printf(Locale.ROOT, "  game loops: longest gap %.0f ms, %.0f gaps over a server frame (100 ms)%n", maxGap, stallsN);
        System.out.printf(Locale.ROOT, "RESULT players=%d inGame=%d gameCpu=%.2f gameMB=%.0f downKBs=%.2f upKBs=%.2f heapMB=%.0f "
                        + "gateCpu=%.1f gcPerSec=%.2f gcMsEach=%.1f maxGapMs=%.0f stalls=%.0f%n",
                players, inGame.get(), avg[2] / games, avg[4] / games, avg[5] / games, avg[6] / games, avg[1],
                avg[0], gcN / seconds2, gcN > 0 ? gcMs / gcN : 0, maxGap, stallsN);
    }

    private static double num(String s, String regex) {
        Matcher m = Pattern.compile(regex).matcher(s);
        return m.find() ? Double.parseDouble(m.group(1)) : -1;
    }

    public static void main(String[] args) throws Exception {
        String gateway = "http://127.0.0.1:18090";
        Path data = Path.of("../assets/quake2-data");
        int players = 4, seconds = 60;
        double stagger = 2;
        String playPassword = null;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--gateway": gateway = args[++i]; break;
                case "--players": players = Integer.parseInt(args[++i]); break;
                case "--seconds": seconds = Integer.parseInt(args[++i]); break;
                case "--stagger": stagger = Double.parseDouble(args[++i]); break;
                case "--data": data = Path.of(args[++i]); break;
                case "--play-password": playPassword = args[++i]; break;
                default: throw new IllegalArgumentException("unknown option " + args[i]);
            }
        }
        new LoadTest(gateway, data, playPassword).run(players, seconds, stagger);
        System.exit(0);
    }
}
