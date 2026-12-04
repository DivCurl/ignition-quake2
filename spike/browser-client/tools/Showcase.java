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
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Screenshots and recordings for the README, and latency runs: drives Chrome (headless, on the
 * machine's GPU) over the DevTools protocol (JDK only) through a script of steps against a gateway,
 * recording the game's canvas and its sound (WebM: VP9 and Opus; Chrome's MP4 recorder hung
 * headless on the GPU) and saving screenshots. DevTools port: Q2_CDP_PORT (default 9240).
 *
 * java Showcase.java <chrome.exe> <script> <out dir> [profile dir]
 *
 * The script: one step a line ("#" comments). The game data stays in the profile between runs.
 *   size W H                      the window (before "page"); the play page's bar takes ~35 px
 *   page URL                      open a page (the gateway's start page first)
 *   js EXPRESSION                 run JavaScript on the page, print its value (promises awaited)
 *   start GAME MAP [SKILL]        start a single-player game on the gateway and open its play page
 *   join MATCH [NAME]             join a match on the gateway, as Join on the start page
 *   waitload                      wait for the level (the loading screen gone), then 3 s more
 *   cmd TEXT                      a console command (client/page.c's q2_cmd)
 *   look YAW PITCH                turn the view there (read back with viewpos, corrected)
 *   at X Y Z YAW PITCH            teleport there and look (the level's coordinates)
 *   ahead CLASS DIST [SIDE] [UP]  spawn an entity DIST units ahead (SIDE to the right), facing us
 *   hold KEY MS | down KEY | up KEY   a key (w a s d space ctrl left right up down)
 *   turn DEG MS                   turn DEG (left +) over MS, smoothly (cl_yawspeed for the time)
 *   sleep MS
 *   shot FILE [page|view]         screenshot of the canvas (or the whole page, or the viewport as it
 *                                 is, without a relayout: Perspective) to out dir
 *   rec start | rec pause | rec resume | rec stop FILE   a recording on this page; paused parts
 *                                 are left out (a new game is a new page: one file a scene)
 *   mark, then count LABEL REGEX  the console lines matching since the mark, and the round trip
 *                                 (for latency runs: "prediction miss" with cl_showmiss 1, "clamp"
 *                                 with showclamp 1; see LagProxy)
 */
public class Showcase {
    static final HttpClient HTTP = HttpClient.newHttpClient();
    static WebSocket ws;
    static final AtomicInteger ids = new AtomicInteger();
    static final Map<Integer, CompletableFuture<String>> pending = new ConcurrentHashMap<>();
    static Path out;

    /** Before the page's scripts: every audio node connected to the speakers is also tapped, for the recorder */
    static final String RECORDER = String.join("\n",
            "(() => {",
            "  const taps = new Map(), connect = AudioNode.prototype.connect;",
            "  AudioNode.prototype.connect = function (target, ...rest) {",
            "    const r = connect.call(this, target, ...rest);",
            "    if (target instanceof AudioDestinationNode) {",
            "      let tap = taps.get(target.context);",
            "      if (!tap) { tap = target.context.createMediaStreamDestination(); taps.set(target.context, tap); }",
            "      connect.call(this, tap);",
            "    }",
            "    return r;",
            "  };",
            "  const log = [], cl = console.log;   // the game's console output (play.js prints it with console.log)",
            "  console.log = function (...a) { log.push(a.join(' ')); if (log.length > 20000) log.shift(); return cl.apply(this, a); };",
            "  window.__show = {",
            "    log,",
            "    start() {",
            "      const canvas = document.getElementById('canvas');",
            "      const tracks = [...canvas.captureStream(30).getVideoTracks()];",
            "      for (const t of taps.values()) tracks.push(...t.stream.getAudioTracks());",
            "      const types = ['video/webm;codecs=vp9,opus', 'video/mp4;codecs=avc1.640033,mp4a.40.2',",
            "        'video/mp4'];",
            "      const type = types.find(t => MediaRecorder.isTypeSupported(t));",
            "      const chunks = [];",
            "      const rec = new MediaRecorder(new MediaStream(tracks), { mimeType: type, videoBitsPerSecond: 3e6, audioBitsPerSecond: 128e3 });",
            "      rec.ondataavailable = e => e.data.size && chunks.push(e.data);",
            "      rec.start(1000);",
            "      const meters = [...taps.keys()].map(ctx => { const a = ctx.createAnalyser(); a.fftSize = 2048;",
            "        ctx.createMediaStreamSource(taps.get(ctx).stream).connect(a); return a; });",
            "      const buf = new Float32Array(2048);",
            "      this.cur = { rec, chunks, type, peak: 0 };",
            "      this.cur.timer = setInterval(() => { for (const a of meters) { a.getFloatTimeDomainData(buf);",
            "        for (const v of buf) this.cur.peak = Math.max(this.cur.peak, Math.abs(v)); } }, 50);",
            "      return type + ', ' + canvas.width + 'x' + canvas.height + ', audio tracks: ' + (tracks.length - 1);",
            "    },",
            "    stop(name) {",
            "      const { rec, chunks, type } = this.cur;",
            "      clearInterval(this.cur.timer);",
            "      return new Promise(res => {",
            "        rec.onstop = () => {",
            "          const a = document.createElement('a');",
            "          a.href = URL.createObjectURL(new Blob(chunks, { type: type.split(';')[0] }));",
            "          a.download = name; document.body.appendChild(a); a.click();",
            "          res('saved ' + name + ', ' + chunks.reduce((n, c) => n + c.size, 0) + ' bytes, loudest ' + this.cur.peak.toFixed(3));",
            "        };",
            "        rec.stop();",
            "      });",
            "    }",
            "  };",
            "})();");

    public static void main(String[] a) throws Exception {
        String chrome = a[0];
        List<String> steps = Files.readAllLines(Path.of(a[1]));
        out = Path.of(a[2]).toAbsolutePath();
        Files.createDirectories(out);
        Path profile = a.length > 3 ? Path.of(a[3]).toAbsolutePath() : Files.createTempDirectory("q2show-");
        String size = "1920,1115";
        for (String s : steps) {
            if (s.startsWith("size ")) {
                size = s.substring(5).trim().replace(' ', ',');
            }
        }
        String port = System.getenv().getOrDefault("Q2_CDP_PORT", "9240");
        List<String> cmd = new ArrayList<>(List.of(chrome, "--headless=new", "--remote-debugging-port=" + port,
                "--user-data-dir=" + profile, "--window-size=" + size, "--force-device-scale-factor=1",
                "--mute-audio", "--autoplay-policy=no-user-gesture-required",
                "--use-angle=d3d11", "--enable-gpu", "--ignore-gpu-blocklist", "about:blank"));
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
            String[] wh = size.split(",");
            call("Emulation.setDeviceMetricsOverride", "{\"width\":" + wh[0] + ",\"height\":" + wh[1]
                    + ",\"deviceScaleFactor\":1,\"mobile\":false}");
            call("Page.addScriptToEvaluateOnNewDocument", "{\"source\":" + quote(RECORDER) + "}");
            call("Browser.setDownloadBehavior", "{\"behavior\":\"allow\",\"downloadPath\":" + quote(out.toString()) + "}");
            for (String raw : steps) {
                String s = raw.trim();
                if (s.isEmpty() || s.startsWith("#") || s.startsWith("size ")) {
                    continue;
                }
                System.out.println("> " + s);
                step(s);
            }
        } finally {
            try {
                call("Browser.close", "{}");
            } catch (Exception e) {
                // gone already
            }
            p.waitFor(5, TimeUnit.SECONDS);
            p.destroyForcibly();
        }
    }

    static void step(String s) throws Exception {
        String[] w = s.split("\\s+");
        String rest = s.indexOf(' ') > 0 ? s.substring(s.indexOf(' ') + 1) : "";
        switch (w[0]) {
            case "page":
                call("Page.navigate", "{\"url\":" + quote(rest) + "}");
                Thread.sleep(3000);
                break;
            case "js":
                System.out.println("  " + eval(rest, true));
                break;
            case "start": {
                String skill = w.length > 3 ? w[3] : "2";
                if (!eval("location.pathname").equals("/system/quake2/")) {
                    call("Page.navigate", "{\"url\":" + quote(eval("location.origin") + "/system/quake2/") + "}");
                    Thread.sleep(3000);
                }
                String r = "";
                for (int i = 0; i < 20; i++) {   // the last game may still be ending (503)
                    r = eval("fetch('/system/quake2/start',{method:'POST',body:new URLSearchParams({game:" + jsq(w[1])
                        + ",map:" + jsq(w[2]) + ",skill:" + jsq(skill) + ",kit:'1',name:'Player'})}).then(r=>r.json())"
                        + ".then(j=>j.game?'/system/quake2/client/index.html?game='+encodeURIComponent(j.game)"
                        + "+(j.gamedir&&j.gamedir!=='baseq2'?'&gamedir='+encodeURIComponent(j.gamedir):''):'error '+JSON.stringify(j))", true);
                    if (r.startsWith("/") || !r.contains("still ending")) {
                        break;
                    }
                    Thread.sleep(2000);
                }
                System.out.println("  " + r);
                if (!r.startsWith("/")) {
                    throw new IllegalStateException("start failed: " + r);
                }
                call("Page.navigate", "{\"url\":" + quote(eval("location.origin") + r) + "}");
                Thread.sleep(2000);
                break;
            }
            case "join": {   // join MATCH_ID: as Join on the start page
                String r = eval("fetch('/system/quake2/join',{method:'POST',body:new URLSearchParams({match:" + jsq(w[1])
                        + ",name:" + jsq(w.length > 2 ? w[2] : "Player") + "})}).then(r=>r.json())"
                        + ".then(j=>j.game?'/system/quake2/client/index.html?game='+encodeURIComponent(j.game)"
                        + "+(j.gamedir&&j.gamedir!=='baseq2'?'&gamedir='+encodeURIComponent(j.gamedir):''):'error '+JSON.stringify(j))", true);
                System.out.println("  " + r);
                if (!r.startsWith("/")) {
                    throw new IllegalStateException("join failed: " + r);
                }
                call("Page.navigate", "{\"url\":" + quote(eval("location.origin") + r) + "}");
                Thread.sleep(2000);
                break;
            }
            case "mark":    // start counting console lines from here
                eval("__show.log.length=0");
                break;
            case "count":   // count LABEL REGEX: console lines matching since "mark", and the round trip
                System.out.println("  " + w[1] + ": " + eval("(()=>{const re=new RegExp(" + jsq(s.split("\\s+", 3)[2])
                        + ");const n=__show.log.filter(l=>re.test(l)).length;"
                        + "const st=Module.q2wsStats||{};return n+' lines, rtt '+Math.round(st.rtt)+' ms'})()"));
                break;
            case "waitload": {
                long until = System.currentTimeMillis() + 300_000;
                while (true) {
                    String card = eval("(()=>{const c=document.getElementById('q2check');if(!c||!c.querySelector('.btn'))return '';"
                            + "c.querySelector('.btn').click();return 'pressed'})()");
                    if (!card.isEmpty()) {
                        System.out.println("  browser check: " + card);
                    }
                    String ok = eval("!!(window.Module&&Module.q2running&&document.getElementById('loading').style.display==='none'"
                            + "&&document.getElementById('map').textContent)");
                    if (ok.equals("true")) {
                        break;
                    }
                    if (System.currentTimeMillis() > until) {
                        throw new IllegalStateException("the level didn't load: " + eval("document.getElementById('loadingText').textContent"));
                    }
                    Thread.sleep(1000);
                }
                eval("(()=>{const s=document.createElement('style');s.textContent='#mouseHint{display:none!important}';document.head.appendChild(s)})()");
                Thread.sleep(3000);
                System.out.println("  in " + eval("document.getElementById('map').textContent") + ", canvas "
                        + eval("(()=>{const c=document.getElementById('canvas');const r=c.getBoundingClientRect();"
                        + "return c.width+'x'+c.height+' shown '+r.width+'x'+r.height+' at '+r.left+','+r.top})()"));
                break;
            }
            case "cmd":
                q2cmd(rest);
                Thread.sleep(300);
                break;
            case "look":
                look(Double.parseDouble(w[1]), Double.parseDouble(w[2]));
                break;
            case "at":
                q2cmd("teleport " + w[1] + " " + w[2] + " " + w[3]);
                Thread.sleep(800);
                look(Double.parseDouble(w[4]), Double.parseDouble(w[5]));
                break;
            case "ahead": {
                double[] v = viewpos();
                double dist = Double.parseDouble(w[2]), side = w.length > 3 ? Double.parseDouble(w[3]) : 0;
                double up = w.length > 4 ? Double.parseDouble(w[4]) : 0;
                double yaw = Math.toRadians(v[4]);
                double x = v[0] + dist * Math.cos(yaw) + side * Math.sin(yaw);
                double y = v[1] + dist * Math.sin(yaw) - side * Math.cos(yaw);
                double face = (v[4] + 180) % 360;
                q2cmd(String.format(Locale.ROOT, "spawnentity %s %.0f %.0f %.0f 0 %.0f 0", w[1], x, y, v[2] - 22 + up, face));
                // One at a time: a new monster's models and sounds go to the client in one reliable message
                Thread.sleep(1200);
                break;
            }
            case "hold":
                key("keyDown", w[1]);
                Thread.sleep(Long.parseLong(w[2]));
                key("keyUp", w[1]);
                break;
            case "down":
                key("keyDown", w[1]);
                break;
            case "up":
                key("keyUp", w[1]);
                break;
            case "turn": {
                double deg = Double.parseDouble(w[1]);
                long ms = Long.parseLong(w[2]);
                q2cmd(String.format(Locale.ROOT, "cl_yawspeed %.2f", Math.abs(deg) * 1000.0 / ms));
                q2cmd(deg > 0 ? "+left" : "+right");
                Thread.sleep(Math.max(0, ms - 100));   // held from 0.1 s before (see look)
                q2cmd(deg > 0 ? "-left" : "-right");
                q2cmd("cl_yawspeed 140");
                break;
            }
            case "sleep":
                Thread.sleep(Long.parseLong(w[1]));
                break;
            case "shot":
                shot(out.resolve(w[1]), w.length > 2 ? w[2] : "");
                break;
            case "rec":
                switch (w[1]) {
                    case "start":
                        System.out.println("  " + eval("__show.start()"));
                        break;
                    case "pause":
                        eval("__show.cur.rec.pause()");
                        break;
                    case "resume":
                        eval("__show.cur.rec.resume()");
                        break;
                    case "stop":
                        System.out.println("  " + eval("__show.stop(" + jsq(w[2]) + ")", true));
                        Thread.sleep(3000);
                        break;
                    default:
                        throw new IllegalArgumentException(s);
                }
                break;
            default:
                throw new IllegalArgumentException("unknown step: " + s);
        }
    }

    /** x y z pitch yaw from viewpos (it prints to the page's output) */
    static double[] viewpos() throws Exception {
        eval("__show.log.length=0");
        q2cmd("viewpos");
        Thread.sleep(300);
        String o = eval("__show.log.join('\\n')");
        Matcher m = Pattern.compile("position: (-?\\d+) (-?\\d+) (-?\\d+), angles: (-?\\d+) (-?\\d+) (-?\\d+)").matcher(o);
        if (!m.find()) {
            throw new IllegalStateException("no viewpos: " + o);
        }
        return new double[] {Double.parseDouble(m.group(1)), Double.parseDouble(m.group(2)), Double.parseDouble(m.group(3)),
                Double.parseDouble(m.group(4)), Double.parseDouble(m.group(5))};
    }

    /** Turns to YAW and PITCH (Quake's: yaw 0 east, 90 north; pitch down positive), within a degree or two */
    static void look(double yaw, double pitch) throws Exception {
        // lookspring levels the view when a look key is let go; centerview eases back over
        // cl_centertime (and undoes a turn made meanwhile), force_centerview doesn't
        q2cmd("lookspring 0; cl_centertime 0; force_centerview");
        Thread.sleep(300);
        for (int i = 0; i < 5; i++) {
            double[] v = viewpos();
            double dy = ((yaw - v[4]) % 360 + 540) % 360 - 180;
            double dp = pitch - (v[3] > 180 ? v[3] - 360 : v[3]);
            if (Math.abs(dy) < 1.5 && Math.abs(dp) < 1.5) {
                break;
            }
            // A key typed at the console counts as held from 0.1 s before: each turn takes 0.5 s
            // in all, at the speed that covers the angle
            if (Math.abs(dy) >= 1.5) {
                q2cmd(String.format(Locale.ROOT, "cl_yawspeed %.2f", Math.abs(dy) / 0.5));
                q2cmd(dy > 0 ? "+left" : "+right");
                Thread.sleep(400);
                q2cmd(dy > 0 ? "-left" : "-right");
            }
            if (Math.abs(dp) >= 1.5) {
                q2cmd(String.format(Locale.ROOT, "cl_pitchspeed %.2f", Math.abs(dp) / 0.5));
                q2cmd(dp > 0 ? "+lookdown" : "+lookup");
                Thread.sleep(400);
                q2cmd(dp > 0 ? "-lookdown" : "-lookup");
            }
            Thread.sleep(200);
        }
        q2cmd("cl_yawspeed 140; cl_pitchspeed 150");
        double[] v = viewpos();
        System.out.println(String.format(Locale.ROOT, "  at %.0f %.0f %.0f, pitch %.0f yaw %.0f", v[0], v[1], v[2], v[3], v[4]));
    }

    static void q2cmd(String text) throws Exception {
        eval("Module.ccall('q2_cmd', null, ['string'], [" + quote(text) + "])");
    }

    static final Map<String, String[]> KEYS = Map.ofEntries(
            Map.entry("w", new String[] {"w", "KeyW", "87"}), Map.entry("a", new String[] {"a", "KeyA", "65"}),
            Map.entry("s", new String[] {"s", "KeyS", "83"}), Map.entry("d", new String[] {"d", "KeyD", "68"}),
            Map.entry("space", new String[] {" ", "Space", "32"}), Map.entry("ctrl", new String[] {"Control", "ControlLeft", "17"}),
            Map.entry("left", new String[] {"ArrowLeft", "ArrowLeft", "37"}), Map.entry("right", new String[] {"ArrowRight", "ArrowRight", "39"}),
            Map.entry("up", new String[] {"ArrowUp", "ArrowUp", "38"}), Map.entry("down", new String[] {"ArrowDown", "ArrowDown", "40"}));

    static void key(String type, String name) throws Exception {
        String[] k = KEYS.get(name);
        if (k == null) {
            throw new IllegalArgumentException("unknown key " + name);
        }
        call("Input.dispatchKeyEvent", "{\"type\":\"" + type + "\",\"key\":" + quote(k[0]) + ",\"code\":\"" + k[1]
                + "\",\"windowsVirtualKeyCode\":" + k[2] + ",\"nativeVirtualKeyCode\":" + k[2] + "}");
    }

    static void shot(Path file, String what) throws Exception {
        String clip = "";
        if (what.equals("view")) {
            // the viewport as it is: no relayout (Perspective's breakpoint containers would rebuild their views)
        } else if (!what.equals("page")) {
            String r = eval("(()=>{const r=document.getElementById('canvas').getBoundingClientRect();return [r.left,r.top,r.width,r.height].join(',')})()");
            String[] c = r.split(",");
            clip = ",\"clip\":{\"x\":" + c[0] + ",\"y\":" + c[1] + ",\"width\":" + c[2] + ",\"height\":" + c[3] + ",\"scale\":1}";
        } else {
            clip = ",\"captureBeyondViewport\":true";
        }
        String r = call("Page.captureScreenshot", "{\"format\":\"png\"" + clip + "}");
        Matcher m = Pattern.compile("\"data\":\"([^\"]+)\"").matcher(r);
        if (m.find()) {
            Files.write(file, Base64.getDecoder().decode(m.group(1)));
            System.out.println("  screenshot " + file.getFileName());
        } else {
            System.out.println("  screenshot failed: " + r);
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
        return v.startsWith("\"") ? v.substring(1, v.length() - 1).replace("\\\"", "\"").replace("\\n", "\n") : v;
    }

    static String jsq(String s) {
        return "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'";
    }

    static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
    }

    static String call(String method, String params) throws Exception {
        int id = ids.incrementAndGet();
        CompletableFuture<String> f = new CompletableFuture<>();
        pending.put(id, f);
        ws.sendText("{\"id\":" + id + ",\"method\":\"" + method + "\",\"params\":" + params + "}", true).get();
        return f.get(180, TimeUnit.SECONDS);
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
                }
            }
            w.request(1);
            return null;
        }
    }
}
