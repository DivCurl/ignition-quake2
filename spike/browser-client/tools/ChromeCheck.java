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
 * Spike tool: drives headless Chrome over the DevTools protocol (JDK only, no libraries) to play
 * the browser client against the bridge: load the page, wait, print the client's WebSocket counters
 * and console, walk forward and turn, and save screenshots.
 *
 * java ChromeCheck.java <chrome.exe> <page url> <out dir> [seconds before input] [profile dir] [Mbit/s]
 *                        [console command]
 *
 * With Mbit/s (not 0), the page's downloads are throttled to that speed (Chrome's network
 * emulation). With a console command, it is run at the end (client/page.c's q2_cmd), and 15 s
 * later the page's address, renderer and frame rate are printed with a last screenshot: for
 * example "vid_renderer soft; vid_restart" tests the switch to the other client build. The command
 * "combat" runs a scripted fight instead (single-player only, which allows the cheats it uses):
 * god mode and all weapons, eight tough monsters spawned around the player, 20 s of blaster fire
 * while turning, with the traffic and frame rate over that time.
 *
 * Environment: Q2_CDP_PORT, the DevTools port (default 9223), to run several at once;
 * Q2_CHROME_GPU=1 to draw with the machine's GPU instead of SwiftShader; Q2_CLICK=SELECTOR to
 * screenshot the opening page and click something on it first (the start page's #spStart);
 * Q2_WINDOW=W,H for the window size (default 1024,768); Q2_EVAL=EXPRESSION to print a JavaScript
 * expression's value at the end; Q2_PRE=COMMAND to run a console command before the walk (one that
 * needs the player alive, as a save); Q2_JS=EXPRESSION to run on the opening page before the click
 * (a Player bar setting: localStorage.setItem('q2.diag','on')); Q2_JS_PLAY=EXPRESSION to run in
 * play before the console command, its value (or a promise's) printed; Q2_GESTURE=1 to click as a
 * person would (the start page then opens the game in a tab of its own; the tabs are listed);
 * Q2_JS_CLICK=EXPRESSION to run on the page just before the click (a choice on the page).
 */
public class ChromeCheck {
    static final HttpClient HTTP = HttpClient.newHttpClient();
    static WebSocket ws;
    static final AtomicInteger ids = new AtomicInteger();
    static final Map<Integer, CompletableFuture<String>> pending = new ConcurrentHashMap<>();
    static final List<String> console = new ArrayList<>();

    /** The data loader's metrics without the per-pack list and the browser details */
    static final String SUMMARY = "(()=>{const s=Module.q2dataStats;if(!s)return 'null';"
            + "return JSON.stringify(Object.assign({},s,{packs:s.packs.length,client:undefined}))})()";

    public static void main(String[] a) throws Exception {
        String chrome = a[0], url = a[1];
        Path out = Path.of(a[2]);
        int wait = a.length > 3 ? Integer.parseInt(a[3]) : 25;
        Files.createDirectories(out);
        Path profile = a.length > 4 ? Path.of(a[4]).toAbsolutePath() : Files.createTempDirectory("q2spike-chrome-");
        Files.createDirectories(profile);
        String port = System.getenv().getOrDefault("Q2_CDP_PORT", "9223");
        List<String> cmd = new ArrayList<>(List.of(chrome, "--headless=new", "--remote-debugging-port=" + port,
                "--user-data-dir=" + profile, "--window-size=" + System.getenv().getOrDefault("Q2_WINDOW", "1024,768"), "--mute-audio"));
        if ("1".equals(System.getenv("Q2_CHROME_GPU"))) {
            cmd.addAll(List.of("--use-angle=d3d11", "--enable-gpu", "--ignore-gpu-blocklist"));
        } else {
            cmd.addAll(List.of("--use-angle=swiftshader", "--enable-unsafe-swiftshader"));
        }
        cmd.add("about:blank");
        Process p = new ProcessBuilder(cmd)
                .redirectErrorStream(true).redirectOutput(out.resolve("chrome.log").toFile()).start();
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
            if (a.length > 5 && Double.parseDouble(a[5]) > 0) {
                double bytesPerSecond = Double.parseDouble(a[5]) * 1_000_000 / 8;
                call("Network.enable", "{}");
                call("Network.emulateNetworkConditions", "{\"offline\":false,\"latency\":5,\"downloadThroughput\":"
                        + (long) bytesPerSecond + ",\"uploadThroughput\":" + (long) bytesPerSecond + "}");
                System.out.println("network throttled to " + a[5] + " Mbit/s");
            }
            call("Page.navigate", "{\"url\":\"" + url + "\"}");
            System.out.println("loading " + url);
            String click = System.getenv("Q2_CLICK");
            if (click != null && !click.isEmpty()) {
                // A page to start from (the start page): screenshot it, then click (e.g. #spStart)
                Thread.sleep(3000);
                String js = System.getenv("Q2_JS");
                if (js != null && !js.isEmpty()) {
                    System.out.println("on the page: " + eval(js));
                    call("Page.reload", "{}");
                    Thread.sleep(3000);
                }
                String beforeClick = System.getenv("Q2_JS_CLICK");
                if (beforeClick != null && !beforeClick.isEmpty()) {
                    System.out.println("before the click: " + eval(beforeClick));
                }
                shot(out.resolve("0-page.png"));
                // Q2_GESTURE=1: the click as a person's (a user gesture), so the page may open a tab
                boolean gesture = "1".equals(System.getenv("Q2_GESTURE"));
                String r = call("Runtime.evaluate", "{\"expression\":" + quote("(()=>{const e=document.querySelector("
                        + quote(click) + ");if(!e)return 'not found';e.click();return 'ok'})()") + ",\"returnByValue\":true"
                        + (gesture ? ",\"userGesture\":true" : "") + "}");
                System.out.println("click " + click + (gesture ? " (as a person)" : "") + ": " + (r.contains("\"ok\"") ? "ok" : r));
                Thread.sleep(2000);
                System.out.println("now at " + eval("location.href"));
                if (gesture) {
                    Thread.sleep(4000);
                    String tabs = HTTP.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/json")).build(),
                            HttpResponse.BodyHandlers.ofString()).body();
                    Matcher t = Pattern.compile("\"type\": \"page\"[\\s\\S]*?\"url\": \"([^\"]+)\"").matcher(tabs);
                    while (t.find()) {
                        System.out.println("tab: " + t.group(1));
                    }
                }
            }

            for (int s = 0; s < wait; s += 5) {
                Thread.sleep(5000);
                // The browser check's card, if it waits for the player: print it, then press Continue
                String card = eval("(()=>{const c=document.getElementById('q2check');if(!c||!c.querySelector('.btn'))return '';"
                        + "const t=c.innerText.replace(/\\s+/g,' ');c.querySelector('.btn').click();return t})()");
                if (!card.isEmpty()) {
                    System.out.println("browser check card (pressed its button): " + card);
                }
                System.out.println("t=" + (s + 5) + "s net " + eval("JSON.stringify(Module.q2wsStats)")
                        + " data " + eval(SUMMARY));
            }
            System.out.println("data loader: " + eval(SUMMARY));
            shot(out.resolve("1-joined.png"));

            // A console command before the walk (Q2_PRE), for one that must run while the player lives
            String pre = System.getenv("Q2_PRE");
            if (pre != null && !pre.isEmpty()) {
                System.out.println("console command before the walk: " + pre);
                eval("Module.ccall('q2_cmd', null, ['string'], [" + quote(pre) + "])");
                Thread.sleep(6000);
            }

            // Walk forward for 2 s, turn right for 1 s, then fire
            key("keyDown", "w", "KeyW", 87);
            Thread.sleep(2000);
            key("keyUp", "w", "KeyW", 87);
            key("keyDown", "ArrowRight", "ArrowRight", 39);
            Thread.sleep(1000);
            key("keyUp", "ArrowRight", "ArrowRight", 39);
            key("keyDown", "Control", "ControlLeft", 17);
            Thread.sleep(500);
            key("keyUp", "Control", "ControlLeft", 17);
            Thread.sleep(1500);
            shot(out.resolve("2-moved.png"));

            double t0 = Double.parseDouble(eval("performance.now()"));
            String s0 = eval("JSON.stringify(Module.q2wsStats)");
            Thread.sleep(10000);
            double t1 = Double.parseDouble(eval("performance.now()"));
            String s1 = eval("JSON.stringify(Module.q2wsStats)");
            System.out.println("10 s window: " + s0 + " -> " + s1 + " over " + (t1 - t0) / 1000 + " s");
            System.out.println("fps (rAF over 3 s): " + eval(
                    "new Promise(r=>{let n=0,t=performance.now();function f(){n++;if(performance.now()-t<3000)requestAnimationFrame(f);else r(n/3)}requestAnimationFrame(f)})", true));
            shot(out.resolve("3-later.png"));

            String play = System.getenv("Q2_JS_PLAY");
            if (play != null && !play.isEmpty()) {
                System.out.println("in play: " + eval(play, true));
            }

            if (a.length > 6 && a[6].equals("combat")) {
                combat(out);
            } else if (a.length > 6) {
                System.out.println("console command: " + a[6]);
                eval("Module.ccall('q2_cmd', null, ['string'], [" + quote(a[6]) + "])");
                Thread.sleep(15000);
                System.out.println("after the command: " + eval("location.href") + " renderer "
                        + eval("window.Q2_RENDERER") + " stored choice " + eval("localStorage.getItem('q2.renderer')"));
                System.out.println("data loader: " + eval(SUMMARY));
                shot(out.resolve("4-after-command.png"));
            }

            System.out.println("data loader, in full: " + eval("JSON.stringify(Module.q2dataStats || null)"));
            String metrics = HTTP.send(HttpRequest.newBuilder(URI.create(url).resolve("/metrics")).build(),
                    HttpResponse.BodyHandlers.ofString()).body();
            int cut = metrics.indexOf(",\"packs\":");
            System.out.println("gateway /metrics: " + (cut > 0 ? metrics.substring(0, cut) + " ...}" : metrics));
            System.out.println("--- console (last 40) ---");
            synchronized (console) {
                console.subList(Math.max(0, console.size() - 40), console.size()).forEach(System.out::println);
            }
            String expr = System.getenv("Q2_EVAL");
            if (expr != null && !expr.isEmpty()) {
                System.out.println("eval: " + eval(expr));
            }
            // Leave the page first, so it sends its last metrics report (pagehide)
            call("Page.navigate", "{\"url\":\"about:blank\"}");
            Thread.sleep(1000);
            call("Browser.close", "{}");
        } finally {
            p.waitFor(5, TimeUnit.SECONDS);
            p.destroyForcibly();
        }
    }

    static void q2cmd(String text) throws Exception {
        eval("Module.ccall('q2_cmd', null, ['string'], [" + quote(text) + "])");
    }

    /** The scripted fight: see the class comment */
    static void combat(Path out) throws Exception {
        q2cmd("god; give all; use blaster; viewpos");
        Thread.sleep(1500);
        // viewpos prints "position: x y z, angles: ..." to the page's output
        String pos = eval("(document.getElementById('output').value.match(/position: -?\\d+ -?\\d+ -?\\d+/g)||[]).pop()||''");
        Matcher m = Pattern.compile("position: (-?\\d+) (-?\\d+) (-?\\d+)").matcher(pos);
        if (!m.find()) {
            System.out.println("combat: no position from viewpos (" + pos + ")");
            return;
        }
        int x = Integer.parseInt(m.group(1)), y = Integer.parseInt(m.group(2)), z = Integer.parseInt(m.group(3));
        System.out.println("combat: player at " + x + " " + y + " " + z);
        // Tough ones that keep fighting a blaster for the whole time: rockets, rails, grenades, bullets
        String[] monsters = {"monster_tank", "monster_gladiator", "monster_chick", "monster_tank_commander",
                "monster_gunner", "monster_medic", "monster_berserk", "monster_infantry"};
        for (int i = 0; i < monsters.length; i++) {
            double ang = Math.toRadians(i * 360.0 / monsters.length);
            q2cmd(String.format(java.util.Locale.ROOT, "spawnentity %s %d %d %d", monsters[i],
                    x + (int) (250 * Math.cos(ang)), y + (int) (250 * Math.sin(ang)), z));
            // One at a time: a new monster's models and sounds go to the client in one reliable
            // message, and several at once overflow it (the server drops the player)
            Thread.sleep(1500);
        }
        Thread.sleep(2000);
        System.out.println("combat: console after spawning: "
                + eval("document.getElementById('output').value.split('\\n').slice(-12).join(' | ')"));
        shot(out.resolve("5-combat-start.png"));
        String s0 = eval("JSON.stringify(Module.q2wsStats)");
        double t0 = Double.parseDouble(eval("performance.now()"));
        double f0 = Double.parseDouble(eval("Module._q2_frame_count()"));
        key("keyDown", "Control", "ControlLeft", 17);
        for (int i = 0; i < 10; i++) {           // turn in bursts while firing
            key("keyDown", "ArrowRight", "ArrowRight", 39);
            Thread.sleep(600);
            key("keyUp", "ArrowRight", "ArrowRight", 39);
            Thread.sleep(1400);
            if (i == 4) {
                shot(out.resolve("6-combat.png"));
            }
        }
        key("keyUp", "Control", "ControlLeft", 17);
        double t1 = Double.parseDouble(eval("performance.now()"));
        double f1 = Double.parseDouble(eval("Module._q2_frame_count()"));
        String s1 = eval("JSON.stringify(Module.q2wsStats)");
        double secs = (t1 - t0) / 1000;
        long down = num(s1, "down") - num(s0, "down"), up = num(s1, "up") - num(s0, "up");
        long pd = num(s1, "packetsDown") - num(s0, "packetsDown"), pu = num(s1, "packetsUp") - num(s0, "packetsUp");
        System.out.printf(java.util.Locale.ROOT,
                "combat: %.1f s, down %.2f KB/s (%.0f packets/s), up %.2f KB/s (%.0f packets/s), %.1f fps%n",
                secs, down / 1024.0 / secs, pd / secs, up / 1024.0 / secs, pu / secs, (f1 - f0) / secs);
        shot(out.resolve("7-combat-end.png"));
    }

    static long num(String json, String field) {
        Matcher m = Pattern.compile("\"" + field + "\":(\\d+)").matcher(json);
        return m.find() ? Long.parseLong(m.group(1)) : 0;
    }

    static void key(String type, String key, String code, int vk) throws Exception {
        call("Input.dispatchKeyEvent", "{\"type\":\"" + type + "\",\"key\":\"" + key + "\",\"code\":\"" + code
                + "\",\"windowsVirtualKeyCode\":" + vk + ",\"nativeVirtualKeyCode\":" + vk + "}");
    }

    static void shot(Path file) throws Exception {
        String r = call("Page.captureScreenshot", "{\"format\":\"png\"}");
        Matcher m = Pattern.compile("\"data\":\"([^\"]+)\"").matcher(r);
        if (m.find()) {
            Files.write(file, Base64.getDecoder().decode(m.group(1)));
            System.out.println("screenshot " + file);
        }
    }

    static String eval(String expr) throws Exception {
        return eval(expr, false);
    }

    static String eval(String expr, boolean await) throws Exception {
        String r = call("Runtime.evaluate", "{\"expression\":" + quote(expr) + ",\"returnByValue\":true"
                + (await ? ",\"awaitPromise\":true" : "") + "}");
        Matcher m = Pattern.compile("\"value\":(\"(?:[^\"\\\\]++|\\\\.)*+\"|[^,}]+)").matcher(r);
        if (!m.find()) {
            return r;
        }
        String v = m.group(1);
        return v.startsWith("\"") ? v.substring(1, v.length() - 1).replace("\\\"", "\"") : v;
    }

    static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    static String call(String method, String params) throws Exception {
        int id = ids.incrementAndGet();
        CompletableFuture<String> f = new CompletableFuture<>();
        pending.put(id, f);
        ws.sendText("{\"id\":" + id + ",\"method\":\"" + method + "\",\"params\":" + params + "}", true).get();
        return f.get(30, TimeUnit.SECONDS);
    }

    static final class Listener implements WebSocket.Listener {
        private final StringBuilder buf = new StringBuilder();

        @Override
        public CompletionStage<?> onText(WebSocket w, CharSequence data, boolean last) {
            buf.append(data);
            if (last) {
                String msg = buf.toString();
                buf.setLength(0);
                Matcher m = Pattern.compile("^\\{\"id\":(\\d+),").matcher(msg);
                if (m.find()) {
                    CompletableFuture<String> f = pending.remove(Integer.parseInt(m.group(1)));
                    if (f != null) {
                        f.complete(msg);
                    }
                } else if (msg.contains("\"Runtime.consoleAPICalled\"")) {
                    Matcher v = Pattern.compile("\"value\":\"((?:[^\"\\\\]++|\\\\.)*+)\"").matcher(msg);
                    StringBuilder line = new StringBuilder();
                    while (v.find()) {
                        line.append(v.group(1)).append(' ');
                    }
                    synchronized (console) {
                        console.add(line.toString().replace("\\n", " ").trim());
                    }
                }
            }
            w.request(1);
            return null;
        }
    }
}
