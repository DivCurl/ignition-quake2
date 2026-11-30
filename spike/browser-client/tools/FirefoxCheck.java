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

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Test tool: drives headless Firefox over WebDriver BiDi (JDK only, no libraries), as
 * ChromeCheck drives Chrome and Edge over their DevTools protocol, which Firefox doesn't speak:
 * load the page (the start page, clicking something on it first, as Start Game), press the
 * browser check's button if its card waits, wait, print a JavaScript expression's value, and save
 * screenshots.
 *
 * java FirefoxCheck.java <firefox.exe> <page url> <out dir> [seconds] [profile dir]
 *
 * Environment: Q2_CLICK=SELECTOR to click something on the page first (the start page's
 * #spStart); Q2_JS_CLICK=EXPRESSION to run on the page just before the click (a choice on the
 * page, as Name in Matches); Q2_EVAL=EXPRESSION to print at the end; Q2_BIDI_PORT, the remote port (default 9330);
 * Q2_WINDOW=W,H for the page's size (default 1024,768).
 */
public class FirefoxCheck {
    static WebSocket ws;
    static final AtomicInteger ids = new AtomicInteger();
    static final Map<Integer, CompletableFuture<String>> pending = new ConcurrentHashMap<>();
    static String context;

    public static void main(String[] a) throws Exception {
        if (a.length < 3) {
            System.err.println("usage: java FirefoxCheck.java <firefox.exe> <page url> <out dir> [seconds] [profile dir]");
            System.exit(2);
        }
        String url = a[1];
        Path out = Path.of(a[2]);
        Files.createDirectories(out);
        int wait = a.length > 3 ? Integer.parseInt(a[3]) : 30;
        Path profile = Path.of(a.length > 4 ? a[4] : out.resolve("profile").toString());
        Files.createDirectories(profile);
        int port = Integer.parseInt(System.getenv().getOrDefault("Q2_BIDI_PORT", "9330"));
        String[] size = System.getenv().getOrDefault("Q2_WINDOW", "1024,768").split(",");

        Process ff = new ProcessBuilder(a[0], "--headless", "--no-remote", "--remote-debugging-port", Integer.toString(port),
                "--profile", profile.toAbsolutePath().toString())
                .redirectErrorStream(true).redirectOutput(out.resolve("firefox.log").toFile()).start();
        try {
            for (int i = 0; i < 60 && ws == null; i++) {
                try {
                    ws = HttpClient.newHttpClient().newWebSocketBuilder()
                            .buildAsync(URI.create("ws://127.0.0.1:" + port + "/session"), new Listener())
                            .get(2, TimeUnit.SECONDS);
                } catch (Exception e) {
                    Thread.sleep(500);
                }
            }
            if (ws == null) {
                throw new IllegalStateException("Firefox's WebDriver BiDi endpoint didn't come up");
            }
            String session = call("session.new", "{\"capabilities\":{\"alwaysMatch\":{\"acceptInsecureCerts\":true}}}");
            System.out.println("browser " + find(session, "\"browserName\":\"([^\"]+)\"") + " " + find(session, "\"browserVersion\":\"([^\"]+)\""));
            // A tab of our own (the first context listed may be Firefox's own, which needs system access)
            context = find(call("browsingContext.create", "{\"type\":\"tab\"}"), "\"context\":\"([^\"]+)\"");
            call("browsingContext.setViewport", "{\"context\":\"" + context + "\",\"viewport\":{\"width\":" + size[0].trim()
                    + ",\"height\":" + size[1].trim() + "}}");
            call("browsingContext.navigate", "{\"context\":\"" + context + "\",\"url\":" + quote(url) + ",\"wait\":\"complete\"}");
            System.out.println("loaded " + url);

            String click = System.getenv("Q2_CLICK");
            if (click != null && !click.isEmpty()) {
                Thread.sleep(2000);
                String before = System.getenv("Q2_JS_CLICK");
                if (before != null && !before.isEmpty()) {
                    System.out.println("before the click: " + eval(before));
                }
                shot(out.resolve("0-page.png"));
                System.out.println("click " + click + ": " + eval("(()=>{const e=document.querySelector(" + quote(click)
                        + ");if(!e)return 'not found';e.click();return 'ok'})()"));
                Thread.sleep(3000);
                System.out.println("now at " + eval("location.href"));
            }
            for (int s = 0; s < wait; s += 5) {
                Thread.sleep(5000);
                String card = eval("(()=>{const c=document.getElementById('q2check');if(!c||!c.querySelector('.btn'))return '';"
                        + "const t=c.innerText.replace(/\\s+/g,' ');c.querySelector('.btn').click();return t})()");
                if (!card.isEmpty()) {
                    System.out.println("browser check card (pressed its button): " + card);
                }
                System.out.println("t=" + (s + 5) + "s " + eval("(()=>{try{return JSON.stringify({net:Module.q2wsStats,"
                        + "map:(Module.q2dataStats.maps.slice(-1)[0]||{}).map,first:Module.q2dataStats.firstFrameSeconds})}catch(e){return String(e)}})()"));
            }
            shot(out.resolve("1-joined.png"));
            String expr = System.getenv("Q2_EVAL");
            if (expr != null && !expr.isEmpty()) {
                System.out.println("eval: " + eval(expr));
            }
            call("session.end", "{}");
        } finally {
            ff.destroy();
            if (!ff.waitFor(10, TimeUnit.SECONDS)) {
                ff.destroyForcibly();
            }
        }
        System.exit(0);
    }

    /** A JavaScript expression's value as a string (promises awaited); an exception as its text. */
    static String eval(String expression) throws Exception {
        String r = call("script.evaluate", "{\"expression\":" + quote(expression) + ",\"target\":{\"context\":\"" + context
                + "\"},\"awaitPromise\":true,\"resultOwnership\":\"none\"}");
        if (r.contains("\"type\":\"exception\"")) {
            return "exception: " + find(r, "\"text\":\"((?:[^\"\\\\]|\\\\.)*)\"");
        }
        Matcher m = Pattern.compile("\"result\":\\{\"type\":\"(\\w+)\"(?:,\"value\":(\"(?:[^\"\\\\]|\\\\.)*\"|[^,}]*))?").matcher(r);
        if (!m.find()) {
            return r;
        }
        String v = m.group(2);
        if (v == null) {
            return m.group(1);
        }
        return v.startsWith("\"") ? unquote(v.substring(1, v.length() - 1)) : v;
    }

    static void shot(Path file) throws Exception {
        String r = call("browsingContext.captureScreenshot", "{\"context\":\"" + context + "\"}");
        Files.write(file, Base64.getDecoder().decode(find(r, "\"data\":\"([^\"]+)\"")));
    }

    static String call(String method, String params) throws Exception {
        int id = ids.incrementAndGet();
        CompletableFuture<String> f = new CompletableFuture<>();
        pending.put(id, f);
        ws.sendText("{\"id\":" + id + ",\"method\":\"" + method + "\",\"params\":" + params + "}", true).join();
        String r = f.get(120, TimeUnit.SECONDS);
        if (r.contains("\"type\":\"error\"")) {
            throw new IllegalStateException(method + ": " + r);
        }
        return r;
    }

    static final class Listener implements WebSocket.Listener {
        private final StringBuilder text = new StringBuilder();

        @Override
        public CompletionStage<?> onText(WebSocket w, CharSequence data, boolean last) {
            text.append(data);
            if (last) {
                String msg = text.toString();
                text.setLength(0);
                Matcher m = Pattern.compile("^\\{\"type\":\"(?:success|error)\",\"id\":(\\d+)|\"id\":(\\d+)").matcher(msg);
                if (m.find()) {
                    int id = Integer.parseInt(m.group(1) != null ? m.group(1) : m.group(2));
                    CompletableFuture<String> f = pending.remove(id);
                    if (f != null) {
                        f.complete(msg);
                    }
                }
            }
            w.request(1);
            return null;
        }
    }

    static String find(String s, String regex) {
        Matcher m = Pattern.compile(regex).matcher(s);
        return m.find() ? m.group(1) : "";
    }

    static String quote(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') {
                sb.append('\\').append(c);
            } else if (c < 0x20) {
                sb.append(String.format("\\u%04x", (int) c));
            } else {
                sb.append(c);
            }
        }
        return sb.append('"').toString();
    }

    static String unquote(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                switch (n) {
                    case 'n': sb.append('\n'); break;
                    case 't': sb.append('\t'); break;
                    case 'r': sb.append('\r'); break;
                    case 'u': sb.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16)); i += 4; break;
                    default: sb.append(n);
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
