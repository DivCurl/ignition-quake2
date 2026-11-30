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

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Smoke test of the Quake II module on a running gateway, as a player would use it: the start
 * page, health, the licenses and the first-visit admin state over HTTP, a deathmatch hosted, listed
 * and ended, then a game started from
 * the start page and played in headless Chrome (spike/browser-client/tools/ChromeCheck.java: the
 * browser check, the game data download, the client connecting over the WebSocket, the first map
 * drawn). Used by scripts/test-ignition-versions; needs a JDK (11 or later) and Google Chrome:
 *
 *   java scripts/lib/SmokeTest.java http://127.0.0.1:18100 [seconds] [ChromeCheck.java] [chrome]
 *
 * Prints one line per check and a last "RESULT" line with key=value pairs; exits 1 on a failure.
 */
public class SmokeTest {

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .cookieHandler(new java.net.CookieManager()).build();
    private static int failures;

    public static void main(String[] a) throws Exception {
        if (a.length < 1) {
            System.err.println("usage: java SmokeTest.java <gateway url> [seconds] [ChromeCheck.java] [chrome]");
            System.exit(2);
        }
        String base = a[0].replaceAll("/+$", "") + "/system/quake2";
        int seconds = a.length > 1 ? Integer.parseInt(a[1]) : 20;
        Path chromeCheck = Path.of(a.length > 2 ? a[2] : "spike/browser-client/tools/ChromeCheck.java");
        String chrome = a.length > 3 ? a[3] : defaultChrome();

        // The start page, its build line and the games it offers
        String page = get(base);
        check("start page", page.contains("Ignition Quake II") && page.contains("id=\"spStart\""), page.length() + " bytes");
        String ignition = find(page, "Ignition Build ([^<]+)<", "?").trim();
        String games = String.join(",", findAll(page, "<option value=\"(baseq2|xatrix|rogue)\" data-music"));
        check("games offered", games.startsWith("baseq2"), games);

        String health = get(base + "/health");
        check("health", health.contains("\"status\":\"ready\""), find(health, "\"status\":\"([^\"]+)\"", "?"));
        String licenses = get(base + "/licenses");
        check("licenses page", licenses.contains("yamagi-quake2.txt") && licenses.contains("yamagi-games.txt"), "");
        String admin = get(base + "/admin/state");
        check("admin state", admin.contains("\"setupRequired\":"), admin);

        // A match: a deathmatch hosted (server only), listed on the start page, ended by its host
        String hosted = post(base + "/start", "mode=deathmatch&map=q2dm1&maxPlayers=4&join=0&name=Smoke");
        String match = find(hosted, "\"match\":\"(\\w+)\"", "");
        boolean listed = !match.isEmpty() && get(base).contains("data-match=\"" + match + "\"");
        String ended = match.isEmpty() ? "" : post(base + "/end", "game=" + match);
        check("deathmatch hosted, listed and ended", listed && ended.equals("{}"), match.isEmpty() ? hosted : "q2dm1, " + match);

        // A game from the start page, in the browser: Start Game, then the client plays it
        Path out = Files.createTempDirectory("q2smoke-");
        String eval = "JSON.stringify({map:(Module.q2dataStats.maps.slice(-1)[0]||{}).map,"
                + "first:Module.q2dataStats.firstFrameSeconds,fps:Module.q2dataStats.fps.avg,"
                + "renderer:Module.q2dataStats.client.renderer,mb:(Module.q2dataStats.bytesDownloaded/1048576).toFixed(1),"
                + "ws:Module.q2wsStats&&Module.q2wsStats.down})";
        ProcessBuilder pb = new ProcessBuilder(javaBin(), chromeCheck.toString(), chrome, base, out.resolve("shots").toString(),
                Integer.toString(seconds), out.resolve("profile").toString(), "0");
        pb.environment().put("Q2_CLICK", "#spStart");
        pb.environment().put("Q2_EVAL", eval);
        pb.environment().putIfAbsent("Q2_CDP_PORT", "9290");
        pb.redirectErrorStream(true);
        Process p = pb.start();
        String result = null;
        List<String> tail = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            for (String line; (line = r.readLine()) != null; ) {
                if (line.startsWith("eval: ")) {
                    result = line.substring(6);
                }
                tail.add(line);
                if (tail.size() > 12) {
                    tail.remove(0);
                }
            }
        }
        p.waitFor();
        String map = find(result, "\"map\":\"([^\"]+)\"", "");
        double first = Double.parseDouble(find(result, "\"first\":([0-9.]+)", "0"));
        String fps = find(result, "\"fps\":([0-9.]+)", "0");
        String mb = find(result, "\"mb\":\"([0-9.]+)\"", "0");
        String renderer = find(result, "\"renderer\":\"([^\"]+)\"", "?");
        long down = Long.parseLong(find(result, "\"ws\":([0-9]+)", "0"));
        boolean played = map.equals("base1") && first > 0 && down > 0;
        check("game played in the browser", played, played
                ? String.format("base1 after %.1f s, %s fps (%s), %s MB of game data, %d bytes from the server", first, fps, renderer, mb, down)
                : "no game: " + (result != null ? result : String.join(" | ", tail)));

        System.out.println("RESULT ignition=" + ignition.replace(' ', '_') + " games=" + games + " first=" + first
                + " fps=" + fps + " renderer=" + renderer + " mb=" + mb);
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void check(String what, boolean ok, String detail) {
        System.out.println((ok ? "  ok    " : "  FAIL  ") + what + (detail.isEmpty() ? "" : ": " + detail));
        if (!ok) {
            failures++;
        }
    }

    private static String get(String url) {
        try {
            HttpResponse<String> r = HTTP.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30)).build(),
                    HttpResponse.BodyHandlers.ofString());
            return r.statusCode() == 200 ? r.body() : "HTTP " + r.statusCode();
        } catch (Exception e) {
            return e.toString();
        }
    }

    private static String post(String url, String form) {
        try {
            HttpResponse<String> r = HTTP.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString());
            return r.body();
        } catch (Exception e) {
            return e.toString();
        }
    }

    private static String find(String s, String regex, String dflt) {
        if (s == null) {
            return dflt;
        }
        Matcher m = Pattern.compile(regex).matcher(s);
        return m.find() ? m.group(1) : dflt;
    }

    private static List<String> findAll(String s, String regex) {
        List<String> out = new ArrayList<>();
        Matcher m = Pattern.compile(regex).matcher(s);
        while (m.find()) {
            out.add(m.group(1));
        }
        return out;
    }

    private static String javaBin() {
        return Path.of(System.getProperty("java.home"), "bin", "java").toString();
    }

    private static String defaultChrome() {
        String os = System.getProperty("os.name").toLowerCase();
        if (os.contains("win")) {
            return "C:/Program Files/Google/Chrome/Application/chrome.exe";
        }
        if (os.contains("mac")) {
            return "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome";
        }
        return "google-chrome";
    }
}
