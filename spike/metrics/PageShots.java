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

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Screenshots of the gateway's pages in headless Chrome over the DevTools protocol (JDK only):
 *
 * java PageShots.java <chrome.exe> <out dir> step...
 *
 * Steps: go:URL, wait:SECONDS, eval:EXPRESSION (its value printed; a promise is awaited),
 * shot:NAME (the whole page, NAME.png in the out dir).
 *
 * Environment: Q2_CDP_PORT (default 9240), Q2_WINDOW=W,H (default 1920,1080), Q2_CHROME_GPU=1 to
 * draw with the machine's GPU.
 */
public class PageShots {
    static final HttpClient HTTP = HttpClient.newHttpClient();
    static WebSocket ws;
    static final AtomicInteger ids = new AtomicInteger();
    static final Map<Integer, CompletableFuture<String>> pending = new ConcurrentHashMap<>();

    public static void main(String[] a) throws Exception {
        String chrome = a[0];
        Path out = Path.of(a[1]);
        Files.createDirectories(out);
        Path profile = Files.createTempDirectory("q2shots-chrome-");
        String port = System.getenv().getOrDefault("Q2_CDP_PORT", "9240");
        String window = System.getenv().getOrDefault("Q2_WINDOW", "1920,1080");
        List<String> cmd = new ArrayList<>(List.of(chrome, "--headless=new", "--remote-debugging-port=" + port,
                "--user-data-dir=" + profile, "--window-size=" + window, "--hide-scrollbars", "--mute-audio"));
        if ("1".equals(System.getenv("Q2_CHROME_GPU"))) {
            cmd.addAll(List.of("--use-angle=d3d11", "--enable-gpu", "--ignore-gpu-blocklist"));
        }
        cmd.add("about:blank");
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(out.resolve("chrome.log").toFile()).start();
        try {
            String target = null;
            for (int i = 0; i < 50 && target == null; i++) {
                Thread.sleep(200);
                try {
                    String json = HTTP.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/json")).build(),
                            HttpResponse.BodyHandlers.ofString()).body();
                    Matcher m = Pattern.compile("\"type\": \"page\"[\\s\\S]*?\"webSocketDebuggerUrl\": \"([^\"]+)\"").matcher(json);
                    if (m.find()) {
                        target = m.group(1);
                    }
                } catch (IOException e) {
                    // not up yet
                }
            }
            if (target == null) {
                throw new IllegalStateException("Chrome's DevTools endpoint didn't come up");
            }
            ws = HTTP.newWebSocketBuilder().buildAsync(URI.create(target), new Listener()).get(10, TimeUnit.SECONDS);
            call("Runtime.enable", "{}");
            call("Page.enable", "{}");
            String[] wh = window.split(",");
            for (int i = 2; i < a.length; i++) {
                String s = a[i];
                if (s.startsWith("go:")) {
                    call("Page.navigate", "{\"url\":" + quote(s.substring(3)) + "}");
                    System.out.println("go " + s.substring(3));
                } else if (s.startsWith("wait:")) {
                    Thread.sleep((long) (Double.parseDouble(s.substring(5)) * 1000));
                } else if (s.startsWith("eval:")) {
                    System.out.println("eval: " + eval(s.substring(5)));
                } else if (s.startsWith("shot:")) {
                    int h = (int) Double.parseDouble(eval("Math.ceil(document.documentElement.scrollHeight)"));
                    call("Emulation.setDeviceMetricsOverride", "{\"width\":" + wh[0] + ",\"height\":" + Math.max(Integer.parseInt(wh[1]), h)
                            + ",\"deviceScaleFactor\":1,\"mobile\":false}");
                    Thread.sleep(600);
                    String r = call("Page.captureScreenshot", "{\"format\":\"png\"}");
                    Matcher m = Pattern.compile("\"data\":\"([^\"]+)\"").matcher(r);
                    if (m.find()) {
                        Files.write(out.resolve(s.substring(5) + ".png"), Base64.getDecoder().decode(m.group(1)));
                        System.out.println("screenshot " + s.substring(5) + ".png (" + wh[0] + "x" + h + ")");
                    }
                    call("Emulation.clearDeviceMetricsOverride", "{}");
                } else {
                    System.out.println("unknown step " + s);
                }
            }
            call("Browser.close", "{}");
        } finally {
            p.waitFor(5, TimeUnit.SECONDS);
            p.destroyForcibly();
        }
    }

    static String eval(String expr) throws Exception {
        String r = call("Runtime.evaluate", "{\"expression\":" + quote(expr) + ",\"returnByValue\":true,\"awaitPromise\":true}");
        Matcher m = Pattern.compile("\"value\":(\"(?:[^\"\\\\]|\\\\.)*\"|[^,}]+)").matcher(r);
        return m.find() ? m.group(1) : r;
    }

    static String call(String method, String params) throws Exception {
        int id = ids.incrementAndGet();
        CompletableFuture<String> f = new CompletableFuture<>();
        pending.put(id, f);
        ws.sendText("{\"id\":" + id + ",\"method\":\"" + method + "\",\"params\":" + params + "}", true).get(10, TimeUnit.SECONDS);
        return f.get(60, TimeUnit.SECONDS);
    }

    static String quote(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                default:
                    if (c < 0x20) {
                        b.append(String.format("\\u%04x", (int) c));
                    } else {
                        b.append(c);
                    }
            }
        }
        return b.append('"').toString();
    }

    static class Listener implements WebSocket.Listener {
        final StringBuilder buf = new StringBuilder();

        @Override
        public CompletionStage<?> onText(WebSocket w, CharSequence data, boolean last) {
            buf.append(data);
            if (last) {
                String msg = buf.toString();
                buf.setLength(0);
                Matcher m = Pattern.compile("^\\{\"id\":(\\d+)").matcher(msg);
                if (m.find()) {
                    CompletableFuture<String> f = pending.remove(Integer.parseInt(m.group(1)));
                    if (f != null) {
                        f.complete(msg);
                    }
                }
            }
            w.request(1);
            return null;
        }
    }
}
