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

package com.quake2.gateway;

import com.quake2.headless.DataMetrics;
import com.quake2.headless.GameServer;
import com.quake2.headless.GameServers;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;
import java.util.regex.Pattern;

/**
 * The module's pages and files, at /system/quake2/:
 *
 * <pre>
 *   (empty)                 the start page
 *   controls                the Controls Help page
 *   licenses[/NAME]         the licenses of this module and of what it includes (from the jar)
 *   static/NAME             the pages' images and scripts (from the jar)
 *   branding/NAME           an optional logo from user-lib/quake2/branding/ (only those the start page shows)
 *   POST start              starts a game for this browser (game, skill, map, loadout; or load: a save of the
 *                           signed-in player's, of that game): {"game": id, "gamedir": dir},
 *                           in the signed-in player's folder, or anonymous (a folder of the game's own);
 *                           with the play password on, needs a play pass: else 401 {"needPassword": true}.
 *                           mode=coop|deathmatch|ctf hosts a match instead (game, map, maxPlayers, fragLimit,
 *                           timeLimit, skill, name; persistent for the admin; join=0 for the server only:
 *                           {"match": id})
 *   POST join               joins a match (match, name): {"game": id, "gamedir": dir}
 *   GET  join?match=ID      a link to a match: the start page, which joins it
 *   POST end                ends one of this browser's games (game), or a match it hosts; the admin, any game
 *   POST player/signin      signs in (name, password): the player, or {"new": true} for a name and password
 *                           not seen before; create=1 makes the player (keep=1: with this browser's
 *                           anonymous game's saves). POST player/signout signs out; POST
 *                           player/deletesave (game, save) deletes one of the signed-in player's saves
 *   POST auth               the play password (password): a play pass cookie for 30 days
 *   GET  admin/state        whether the master password is set, this browser is the admin, the play
 *                           password is on; for the admin, the settings
 *   POST admin/ACTION       setup (code, password), login (password), logout; for the admin: password
 *                           (current, password), settings (maxGames, idleMinutes, playerStorageMB,
 *                           savesKeptDays, playRequired, playPassword), generate (a play password)
 *   client/NAME?game=ID     the browser client, the play page (from the jar: index.html and soft.html, their
 *                           scripts and .wasm, play.js, check.js, renderer.js, build.json)
 *   client/data/...         the game data, for client/q2data.js: manifest.json, GAME/pakN.pk3 (baseq2, xatrix,
 *                           rogue, ctf), baseq2/music/trackNN.ogg, GAME/video/NAME.cin,
 *                           session.json?session=ID (the map that session's game is on, its game, mode,
 *                           and whether its saves are kept),
 *                           saves.json?session=ID (its saves, for this browser's own game),
 *                           probe?bytes=N (the browser check's speed test), POST metrics
 *   health                  the module's state, the games and the transfer metrics, as JSON
 *   metrics, connections    the admin's Metrics and Connections pages, their data and settings (MetricsRoutes)
 * </pre>
 *
 * Ignition includes the servlet name in getPathInfo(), so paths arrive as "/quake2/...".
 */
public class Quake2Servlet extends HttpServlet {

    private static final Logger logger = LoggerFactory.getLogger("Quake2.Servlet");

    private static final Pattern CLIENT_FILE = Pattern.compile("[a-z0-9-]+\\.(html|js|wasm|json)");
    // Each game's packs (baseq2, and the mission packs' and CTF's folders); the music is shared
    private static final Pattern PACK = Pattern.compile("(baseq2|xatrix|rogue|ctf)/pak\\d{1,3}\\.pk3");
    private static final Pattern MUSIC = Pattern.compile("baseq2/music/track\\d{2}\\.ogg");
    private static final Pattern CINEMATIC = Pattern.compile("(baseq2|xatrix|rogue)/video/[a-z0-9_]{1,32}\\.cin");
    private static final Pattern SESSION = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Pattern STATIC_NAME = Pattern.compile("[a-z0-9-]+\\.(js|jpg)");
    private static final Pattern LICENSE_NAME = Pattern.compile("[A-Za-z0-9-]+(\\.(txt|md))?");
    private static final Pattern BROWSER_ID = Pattern.compile("[a-f0-9]{32}");
    private static final Pattern PLAYER_NAME = Players.NAME;
    private static final long SIGN_IN_SECONDS = 365L * 24 * 60 * 60;
    /** This browser's id: which games are its own */
    static final String BROWSER_COOKIE = "q2browser";
    private static final java.security.SecureRandom RANDOM = new java.security.SecureRandom();
    private static final int PROBE_MAX = 4 * 1048576;
    private static final byte[] PROBE = new byte[PROBE_MAX];

    static {
        new Random(1).nextBytes(PROBE);   // bytes that don't compress
    }

    /**
     * Put at the top of each client page: the WebSocket on this gateway (client/q2ws.js). The
     * game data comes from client/data/, relative to the page, as client/q2data.js expects.
     */
    private static final String PAGE_CONFIG = "<script>window.Q2_WS_URL=(location.protocol==='https:'?'wss:':'ws:')"
            + "+'//'+location.host+'/system/quake2-ws';</script>";

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String path = route(req);
        Quake2Module m = GatewayHook.getModule();
        if (path.startsWith("client/data/")) {
            data(m, path.substring("client/data/".length()), req, resp);
            return;
        }
        if (path.startsWith("client/")) {
            client(path.substring("client/".length()), req, resp);
            return;
        }
        if (path.startsWith("static/")) {
            serveStatic(path.substring("static/".length()), resp);
            return;
        }
        if (path.startsWith("licenses/")) {
            serveLicense(path.substring("licenses/".length()), resp);
            return;
        }
        if (path.startsWith("branding/")) {
            serveBranding(m, path.substring("branding/".length()), resp);
            return;
        }
        if (MetricsRoutes.handlesGet(path)) {   // the admin's Metrics and Connections pages
            MetricsRoutes.get(m, path, req, resp);
            return;
        }
        if (path.startsWith("demo/") && GatewayHook.extension() != null) {   // the demo build's routes
            GatewayHook.extension().handle(path.substring(5), false, browserId(req, null), m != null && isAdmin(m, req), req, resp);
            return;
        }
        switch (path) {
            case "": {
                String browser = browserId(req, resp);
                Players.Info me = m != null ? signedIn(m, req) : null;
                if (m != null) {   // a visit in the connection log (while it records)
                    m.connections().visit(browser, m.connections().where(req), me == null ? null : me.name);
                }
                html(resp, Pages.start(m, browser, m != null && isAdmin(m, req), me));
                return;
            }
            case "admin/state":
                if (m != null) {
                    m.connections().seen(browserId(req, null));   // the start page's own request: its visit goes on
                }
                adminState(m, req, resp);
                return;
            case "join": {   // a shared link: the start page joins the match (with the Player bar's settings)
                String match = req.getParameter("match");
                resp.sendRedirect("/system/quake2/" + (match != null && SESSION.matcher(match).matches() ? "?match=" + match : ""));
                return;
            }
            case "controls":
                html(resp, Pages.controls());
                return;
            case "licenses":
                html(resp, Pages.licenses());
                return;
            case "client":
                resp.sendRedirect(req.getContextPath() + "/system/quake2/client/index.html");
                return;
            case "health":
                json(resp, 200, m == null ? "{\"status\":\"not running\"}" : m.healthJson(isAdmin(m, req)));
                return;
            default:
                resp.sendError(404);
        }
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String path = route(req);
        Quake2Module m = GatewayHook.getModule();
        if (path.equals("client/data/metrics") && m != null) {
            if (!playAllowed(m, req)) {
                resp.setStatus(401);
                return;
            }
            byte[] body = req.getInputStream().readNBytes(DataMetrics.MAX_REPORT_BYTES + 1);
            boolean ok = m.metrics().clientReport(new String(body, StandardCharsets.UTF_8), req.getRemoteAddr());
            resp.setStatus(ok ? 204 : 400);
            return;
        }
        if (!isSameOrigin(req)) {
            json(resp, 403, "{\"error\":\"Not from this gateway's pages\"}");
            return;
        }
        if (m == null) {
            json(resp, 503, "{\"error\":\"The Quake II module is not running\"}");
            return;
        }
        if (path.startsWith("demo/") && GatewayHook.extension() != null) {   // the demo build's routes
            GatewayHook.extension().handle(path.substring(5), true, browserId(req, null), isAdmin(m, req), req, resp);
            return;
        }
        m.connections().seen(browserId(req, null));   // the start page's actions: its visit goes on
        if (MetricsRoutes.handlesPost(path)) {   // Admin Settings' connection log
            MetricsRoutes.post(m, path, req, resp);
            return;
        }
        if (path.startsWith("admin/")) {
            adminPost(m, path.substring("admin/".length()), req, resp);
            return;
        }
        if (path.equals("auth")) {
            auth(m, req, resp);
            return;
        }
        if (path.equals("player/signin")) {
            signIn(m, req, resp);
            return;
        }
        if (path.equals("player/deletesave")) {
            Players.Info me = signedIn(m, req);
            if (me == null) {
                error(resp, 401, "Sign in to delete saves.");
                return;
            }
            try {
                if (m.players().deleteSave(me, req.getParameter("game"), req.getParameter("save"))) {
                    ok(resp, null);
                } else {
                    error(resp, 404, "No such save.");
                }
            } catch (IOException e) {
                logger.warn("Quake II: could not delete a save: {}", e.getMessage());
                error(resp, 500, "Could not delete the save.");
            }
            return;
        }
        if (path.equals("player/signout")) {
            // This browser's game in the player's folder ends too: the next person at this browser
            // mustn't continue it, or load and overwrite the player's saves through it. So does an
            // anonymous game whose saves go to the player when it ends (kept at sign-in): its saves
            // are copied now, before anyone else can save in it
            Players.Info me = signedIn(m, req);
            String browser = browserId(req, null);
            if (me != null && browser != null && m.games() != null) {
                for (GameServer g : m.games().ownedBy(browser)) {
                    if (me.dir.equals(g.userdir()) || g.keepsSavesFor(me.dir)) {
                        m.games().end(g.id());
                    }
                }
            }
            setCookie(req, resp, Players.COOKIE, "", 0, "Lax");
            ok(resp, null);
            return;
        }
        GameServers games = m.games();
        String browser = browserId(req, null);
        switch (path) {
            case "start": {
                if (!playAllowed(m, req)) {
                    json(resp, 401, "{\"error\":\"The play password is needed.\",\"needPassword\":true}");
                    return;
                }
                if (games == null) {
                    json(resp, 503, "{\"error\":" + Json.string("Not ready: " + m.status()) + "}");
                    return;
                }
                if (browser == null) {
                    json(resp, 400, "{\"error\":\"Open the start page first\"}");
                    return;
                }
                GameServer.Options o = new GameServer.Options();
                o.owner = browser;
                o.skill = clamp(req.getParameter("skill"), 0, 3, 1);
                // A match shows the signed-in player's name, or the one typed (Name in Matches)
                Players.Info me = signedIn(m, req);
                String name = req.getParameter("name");
                o.player = me != null ? me.name
                        : name != null && PLAYER_NAME.matcher(name.trim()).matches() ? name.trim() : null;
                String game = req.getParameter("game");
                o.game = game != null && m.playableGames().contains(game) ? game : "baseq2";
                // A new game on any of the game's levels (Single Player's Level); else its first
                String level = req.getParameter("map");
                if (level != null && m.maps(o.game).contains(level.trim().toLowerCase(java.util.Locale.ROOT))) {
                    o.map = level.trim().toLowerCase(java.util.Locale.ROOT);
                }
                // The full loadout, on any level (the start page's checkbox; kit=1 from a start page
                // cached before it was renamed)
                o.kit = ("1".equals(req.getParameter("loadout")) || "1".equals(req.getParameter("kit")))
                        && o.map != null;
                String mode = String.valueOf(req.getParameter("mode"));
                if (mode.equals("coop") || mode.equals("deathmatch") || mode.equals("ctf")) {
                    hostMatch(m, games, o, mode, browser, req, resp);
                    return;
                }
                // Single-player: in the signed-in player's folder (their saves are kept), or
                // anonymous: a folder of the game's own, deleted with the game
                o.userdir = me != null ? me.dir : null;
                o.player = me != null ? me.name : null;
                // A save to start from (the Saves card, Continue): one of the signed-in player's,
                // in the chosen game; its map is the one the browser fetches first
                String load = req.getParameter("load");
                if (load != null) {
                    Path ssv = me != null ? Players.saveFile(me, o.game, load) : null;
                    if (ssv == null) {
                        json(resp, 404, "{\"error\":\"No such save: it may have been deleted.\"}");
                        return;
                    }
                    String saveMap = Players.saveMap(ssv);
                    o.load = load;
                    o.map = m.maps(o.game).contains(saveMap) ? saveMap : null;
                    o.kit = false;
                }
                try {
                    // One game per browser, and per player (a signed-in player's saves follow them
                    // to any browser, and a game's folder holds its unit's levels), so a new game
                    // ends the others (an anonymous one's saves with it). One start at a time, so
                    // two at once for the same player can't both run in the player's folder
                    GameServer g;
                    synchronized (START_LOCK) {
                        boolean stopping = false;
                        for (GameServer old : games.list()) {
                            if (browser.equals(old.owner()) || (o.userdir != null && o.userdir.equals(old.userdir()))) {
                                games.end(old.id());
                                stopping |= !old.stopped();   // still in its frame after the wait
                            }
                        }
                        // And one ended earlier, by any path, whose thread is still in the folder
                        for (GameServer old : games.stillStopping()) {
                            stopping |= o.userdir != null && o.userdir.equals(old.userdir());
                        }
                        if (stopping) {
                            json(resp, 503, "{\"error\":\"Your last game is still ending. Try again in a moment.\"}");
                            return;
                        }
                        if (me != null) {
                            m.players().touch(me);   // playing now: the saves' days start again
                        }
                        g = games.create(o);
                    }
                    json(resp, 200, "{\"game\":" + Json.string(g.id()) + ",\"gamedir\":" + Json.string(g.game()) + "}");
                    logger.info("Quake II: game {} started ({}{})", g.id(), g.game(), o.player != null ? ", " + o.player : "");
                } catch (GameServers.FullException e) {
                    json(resp, 503, "{\"error\":" + Json.string("All " + games.maxGames() + " games are in use; try again later") + "}");
                } catch (Exception e) {
                    logger.warn("Quake II: could not start a game: {}", e.getMessage());
                    json(resp, 500, "{\"error\":\"Could not start a game\"}");
                }
                return;
            }
            case "join": {
                if (!playAllowed(m, req)) {
                    json(resp, 401, "{\"error\":\"The play password is needed.\",\"needPassword\":true}");
                    return;
                }
                GameServer g = games != null ? games.find(req.getParameter("match")) : null;
                if (g == null || g.ended() || g.mode() == GameServer.Mode.SINGLE) {
                    json(resp, 404, "{\"error\":\"That match has ended.\"}");
                } else if (browser == null) {
                    json(resp, 400, "{\"error\":\"Open the start page first\"}");
                } else if (g.playerNames().size() >= g.maxPlayers()) {
                    json(resp, 409, "{\"error\":\"That match is full.\"}");
                } else {
                    Players.Info me = signedIn(m, req);
                    String name = req.getParameter("name");
                    g.joining(browser, me != null ? me.name
                            : name != null && PLAYER_NAME.matcher(name.trim()).matches() ? name.trim() : null);
                    json(resp, 200, "{\"game\":" + Json.string(g.id()) + ",\"gamedir\":" + Json.string(g.game()) + "}");
                }
                return;
            }
            case "end": {
                GameServer g = games != null ? games.find(req.getParameter("game")) : null;
                boolean mine = g != null && (g.mode() == GameServer.Mode.SINGLE
                        ? g.owner() == null || g.owner().equals(browser) : browser != null && browser.equals(g.host()));
                if (g == null) {
                    json(resp, 404, "{\"error\":\"No such game\"}");
                } else if (!mine && !isAdmin(m, req)) {
                    json(resp, 403, "{\"error\":\"" + (g.mode() == GameServer.Mode.SINGLE
                            ? "This game belongs to another browser" : "Only the player who started this match can end it") + "\"}");
                } else {
                    if (!mine) {
                        logger.info("Quake II: the admin ended game {}", g.id());
                    }
                    games.end(g.id());
                    json(resp, 200, "{}");
                }
                return;
            }
            default:
                resp.sendError(404);
        }
    }

    /**
     * Hosts a match: co-op or deathmatch on a game's map, or ThreeWave CTF (deathmatch with the ctf
     * game). Anyone allowed to play may join it; the host, or the admin, may end it.
     */
    private static void hostMatch(Quake2Module m, GameServers games, GameServer.Options o, String mode, String browser,
                                  HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if (mode.equals("ctf")) {
            if (!m.ctfAvailable()) {
                json(resp, 400, "{\"error\":\"ThreeWave CTF's data is not on this gateway\"}");
                return;
            }
            o.game = "ctf";
        }
        o.mode = mode.equals("coop") ? GameServer.Mode.COOP : GameServer.Mode.DEATHMATCH;
        String map = String.valueOf(req.getParameter("map")).trim().toLowerCase(java.util.Locale.ROOT);
        if (!m.maps(o.game).contains(map)) {
            json(resp, 400, "{\"error\":\"No such map in that game\"}");
            return;
        }
        o.map = map;
        o.maxPlayers = clamp(req.getParameter("maxPlayers"), 2, 16, 8);
        o.fragLimit = clamp(req.getParameter("fragLimit"), 0, 999, 20);
        o.timeLimit = clamp(req.getParameter("timeLimit"), 0, 999, 15);
        o.persistent = "1".equals(req.getParameter("persistent")) && isAdmin(m, req);   // nobody else could end it
        // One match at a time per browser (the admin may run more), so one browser can't take
        // every game
        if (!isAdmin(m, req)) {
            for (GameServer g : games.list()) {
                if (browser.equals(g.host()) && !g.ended()) {
                    json(resp, 409, "{\"error\":\"You already host a match: end it first (End, under Matches).\"}");
                    return;
                }
            }
        }
        o.host = browser;
        o.owner = null;   // anyone may join
        boolean hostJoins = !"0".equals(req.getParameter("join"));
        try {
            GameServer g = games.create(o);
            logger.info("Quake II: {} match {} started ({} on {}, up to {} players{})", mode, g.id(), o.game, map,
                    o.maxPlayers, o.persistent ? ", kept running" : "");
            if (!hostJoins) {
                json(resp, 200, "{\"match\":" + Json.string(g.id()) + "}");
                return;
            }
            g.joining(browser, o.player);
            json(resp, 200, "{\"game\":" + Json.string(g.id()) + ",\"gamedir\":" + Json.string(g.game()) + "}");
        } catch (GameServers.FullException e) {
            json(resp, 503, "{\"error\":" + Json.string("All " + games.maxGames() + " games are in use; try again later") + "}");
        } catch (Exception e) {
            logger.warn("Quake II: could not start a match: {}", e.getMessage());
            json(resp, 500, "{\"error\":\"Could not start a match\"}");
        }
    }

    // ── Access control (as ignition-quake's) ─────────────────────────────────

    /** The admin's session (SameSite=Strict) and the play pass, both on /system as the browser id */
    static final String ADMIN_COOKIE = "q2admin";
    static final String PLAY_COOKIE = "q2play";
    private static final String TOO_MANY = "Too many attempts. Wait a few minutes and try again.";
    private static final Object START_LOCK = new Object();
    private static final String BUSY = "The gateway is busy checking passwords. Try again in a moment.";

    static String cookie(HttpServletRequest req, String name) {
        jakarta.servlet.http.Cookie[] cookies = req.getCookies();
        if (cookies != null) {
            for (jakarta.servlet.http.Cookie c : cookies) {
                if (name.equals(c.getName())) {
                    return c.getValue();
                }
            }
        }
        return null;
    }

    /**
     * The client's address, which the password lockouts count by: behind a trusted proxy (Admin
     * Settings, Connection Log) the address it forwards, so one player's wrong guesses don't lock
     * out everyone behind the proxy.
     */
    static String clientAddr(Quake2Module m, HttpServletRequest req) {
        return m.connections().address(req);
    }

    static boolean isAdmin(Quake2Module m, HttpServletRequest req) {
        return m.access().isAdmin(cookie(req, ADMIN_COOKIE));
    }

    /** No play password, a current play pass, or the logged-in admin. */
    static boolean playAllowed(Quake2Module m, HttpServletRequest req) {
        AccessControl ac = m.access();
        return ac.playAllowed(cookie(req, PLAY_COOKIE)) || ac.isAdmin(cookie(req, ADMIN_COOKIE));
    }

    private static void setCookie(HttpServletRequest req, HttpServletResponse resp, String name, String value,
                                  long maxAge, String sameSite) {
        resp.addHeader("Set-Cookie", name + "=" + value + "; Path=/system; Max-Age=" + maxAge
                + "; HttpOnly; SameSite=" + sameSite + (isSecure(req) ? "; Secure" : ""));
    }

    /** HTTPS: to the gateway, or to a reverse proxy in front of it that says so (X-Forwarded-Proto). */
    static boolean isSecure(HttpServletRequest req) {
        return req.isSecure() || "https".equalsIgnoreCase(String.valueOf(req.getHeader("X-Forwarded-Proto")).trim());
    }

    /** The signed-in player (the browser's sign-in cookie), or null: anonymous. */
    static Players.Info signedIn(Quake2Module m, HttpServletRequest req) {
        return m.players().find(cookie(req, Players.COOKIE));
    }

    /** This browser's running anonymous single-player game (the newest), or null. */
    private static GameServer anonymousGame(GameServers games, String browser) {
        GameServer found = null;
        if (games != null && browser != null) {
            for (GameServer g : games.ownedBy(browser)) {
                if (g.mode() == GameServer.Mode.SINGLE && !g.keepsSaves() && !g.ended()) {
                    found = g;
                }
            }
        }
        return found;
    }

    /**
     * Sign-in: a name and a password find the player (Players), from any browser. A pair not seen
     * before answers {"new": true} (a mistyped password shows here, before anything is made), and
     * create=1 makes the player; keep=1 gives them this browser's anonymous game's saves when it
     * ends. Counted against the address as the passwords are: a guess finds a player or not.
     */
    private static void signIn(Quake2Module m, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if (!playAllowed(m, req)) {
            json(resp, 401, "{\"error\":\"The play password is needed.\",\"needPassword\":true}");
            return;
        }
        String name = req.getParameter("name"), pw = req.getParameter("password");
        String bad = Players.checkName(name);
        if (bad == null) {
            bad = Players.checkPassword(pw);
        }
        if (bad != null) {
            error(resp, 400, bad);
            return;
        }
        AccessControl ac = m.access();
        String addr = "player:" + clientAddr(m, req);   // counted apart from the play and admin passwords
        // New players: five every 5 minutes from an address, so a script can't fill the folder.
        // Refusals that don't depend on the password come before it's checked: answered after,
        // they would tell a right guess from a wrong one without counting it
        String newAddr = "newplayer:" + clientAddr(m, req);
        boolean create = "1".equals(req.getParameter("create"));
        if (create && m.playerStorageFull()) {
            error(resp, 507, "The gateway's storage for players is full: ask the admin to make room.");
            return;
        }
        if (create && ac.isLockedOut(newAddr)) {
            error(resp, 429, "Too many new players from here. Wait a few minutes and try again.");
            return;
        }
        if (!ac.beginAttempt(addr)) {
            error(resp, 429, TOO_MANY);
            return;
        }
        if (!ac.tryHashing()) {
            ac.undoAttempt(addr);
            error(resp, 429, BUSY);
            return;
        }
        Players players = m.players();
        String id;
        try {
            id = players.id(name, pw);
        } finally {
            ac.doneHashing();
        }
        Players.Info i = players.find(id);
        GameServer anon = anonymousGame(m.games(), browserId(req, null));
        boolean isNew = i == null, keepFailed = false;
        if (isNew) {
            // A name and password that find nobody stay counted, as a wrong password would: asking
            // ("new") and creating alike, so neither is a free guess at someone else's password
            if (!create) {
                json(resp, 200, "{\"new\":true,\"name\":" + Json.string(name.trim()) + ",\"anonSaves\":"
                        + (anon != null ? anon.saveCount() : 0) + ",\"anonGame\":" + (anon != null) + "}");
                return;
            }
            if (m.playerStorageFull()) {   // checked above; filled meanwhile
                error(resp, 507, "The gateway's storage for players is full: ask the admin to make room.");
                return;
            }
            if (!ac.beginAttempt(newAddr)) {   // checked above; another request took the last one meanwhile
                error(resp, 429, "Too many new players from here. Wait a few minutes and try again.");
                return;
            }
            try {
                i = players.create(id, name);
            } catch (IOException e) {
                ac.undoAttempt(newAddr);
                logger.warn("Quake II: could not create a player: {}", e.getMessage());
                error(resp, 500, "Could not create the player on the gateway.");
                return;
            }
            if (anon != null && "1".equals(req.getParameter("keep"))) {
                keepFailed = !anon.keepSavesIn(i.dir);   // false: it ended meanwhile, its saves with it
            }
        } else {
            // A player found: this attempt is taken back, not the address's earlier misses (signing
            // in as a player of one's own mustn't reset the count of guesses at someone else's)
            ac.undoAttempt(addr);
        }
        setCookie(req, resp, Players.COOKIE, id, SIGN_IN_SECONDS, "Lax");
        json(resp, 200, "{\"ok\":true,\"created\":" + isNew + ",\"keepFailed\":" + keepFailed + ",\"name\":" + Json.string(i.name)
                + ",\"saves\":" + GameServer.saveCount(i.dir) + ",\"lastPlayed\":" + i.lastPlayed
                + ",\"keptDays\":" + m.access().getSettings().savesKeptDays
                + ",\"savesDeleted\":" + i.savesDeleted + ",\"savesDeletedDays\":" + i.savesDeletedDays
                + ",\"now\":" + System.currentTimeMillis() + "}");
    }

    /** The play password, for a play pass kept 30 days or until the password changes. */
    private static void auth(Quake2Module m, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        AccessControl ac = m.access();
        if (!ac.isPlayRequired()) {
            ok(resp, null);
            return;
        }
        String addr = "play:" + clientAddr(m, req);   // counted apart from the admin's attempts
        if (!ac.beginAttempt(addr)) {
            error(resp, 429, TOO_MANY);
            return;
        }
        String pass = ac.playPassFor(req.getParameter("password"));
        if (pass == null) {
            error(resp, 401, "That is not the play password.");
            return;
        }
        ac.clearFailures(addr);
        setCookie(req, resp, PLAY_COOKIE, pass, AccessControl.playPassSeconds(), "Lax");
        ok(resp, null);
    }

    private static void adminState(Quake2Module m, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if (m == null) {
            error(resp, 503, "The Quake II module is not running.");
            return;
        }
        AccessControl ac = m.access();
        boolean admin = isAdmin(m, req);
        StringBuilder j = new StringBuilder("{");
        j.append("\"setupRequired\":").append(!ac.isSetUp())
         .append(",\"admin\":").append(admin)
         .append(",\"playRequired\":").append(ac.isPlayRequired())
         .append(",\"playAllowed\":").append(playAllowed(m, req))
         .append(",\"persistent\":").append(ac.isPersistent());
        if (admin) {
            AccessControl.Settings st = ac.getSettings();
            j.append(",\"playPassword\":").append(ac.getPlayPassword() == null ? "null" : Json.string(ac.getPlayPassword()))
             .append(",\"maxGames\":").append(st.maxGames)
             .append(",\"idleMinutes\":").append(st.idleMinutes)
             .append(",\"playerStorageMB\":").append(st.playerStorageMB)
             .append(",\"savesKeptDays\":").append(st.savesKeptDays)
             .append(",\"playersMB\":").append((m.playerStorage()[0] + (1 << 19)) >> 20)
             .append(",\"players\":").append(m.playerStorage()[1]);
            // Game events as tags (GameTags): saved with the other settings
            GameTags t = m.reports() == null ? null : m.reports().tags();
            j.append(",\"tags\":{\"available\":").append(t != null).append(",\"provider\":").append(Json.string(GameTags.PROVIDER))
             .append(",\"enabled\":").append(t != null && t.enabled()).append(",\"names\":").append(t != null && t.names())
             .append(",\"exists\":").append(t != null && t.providerExists()).append('}');
            if (GatewayHook.extension() != null) {   // a demo build: its demo mode in Admin Settings
                j.append(",\"demo\":true");
            }
        }
        resp.setHeader("Cache-Control", "no-store");
        json(resp, 200, j.append('}').toString());
    }

    private static void adminPost(Quake2Module m, String action, HttpServletRequest req, HttpServletResponse resp)
            throws IOException {
        AccessControl ac = m.access();
        String addr = "admin:" + clientAddr(m, req);
        switch (action) {
            case "setup": {
                if (!ac.beginAttempt(addr)) {
                    error(resp, 429, TOO_MANY);
                    return;
                }
                if (!ac.tryHashing()) {
                    ac.undoAttempt(addr);
                    error(resp, 429, BUSY);
                    return;
                }
                String err;
                try {
                    err = ac.setMasterWithSetupCode(req.getParameter("code"), req.getParameter("password"));
                } finally {
                    ac.doneHashing();
                }
                if (err != null && err.startsWith("The setup code")) {
                    error(resp, 401, err);
                    return;
                }
                if (err != null && !AccessControl.isSaveWarning(err)) {
                    ac.undoAttempt(addr);   // the code was right; the new password wasn't
                    error(resp, 400, err);
                    return;
                }
                ac.clearFailures(addr);
                logger.info("Quake II: master password set with the setup code");
                setCookie(req, resp, ADMIN_COOKIE, ac.createAdminSession(), AccessControl.adminSessionSeconds(), "Strict");
                ok(resp, err);
                return;
            }
            case "login":
                if (!ac.isSetUp()) {
                    error(resp, 409, "No master password has been set yet.");
                    return;
                }
                if (!ac.beginAttempt(addr)) {
                    error(resp, 429, TOO_MANY);
                    return;
                }
                if (!ac.tryHashing()) {
                    ac.undoAttempt(addr);
                    error(resp, 429, BUSY);
                    return;
                }
                boolean right;
                int generation = ac.masterGeneration();   // before the check (see createAdminSession)
                try {
                    right = ac.verifyMaster(req.getParameter("password"));
                } finally {
                    ac.doneHashing();
                }
                if (!right) {
                    error(resp, 401, "That is not the master password.");
                    return;
                }
                String session = ac.createAdminSession(generation);
                if (session == null) {
                    error(resp, 401, "The master password was changed just now. Log in with the new one.");
                    return;
                }
                ac.clearFailures(addr);
                setCookie(req, resp, ADMIN_COOKIE, session, AccessControl.adminSessionSeconds(), "Strict");
                ok(resp, null);
                return;
            case "logout":
                ac.endAdminSession(cookie(req, ADMIN_COOKIE));
                setCookie(req, resp, ADMIN_COOKIE, "", 0, "Strict");
                ok(resp, null);
                return;
            default:
                break;
        }

        // Everything below needs the logged-in admin
        if (!isAdmin(m, req)) {
            error(resp, 401, "Log in to Admin Settings first.");
            return;
        }
        switch (action) {
            case "password": {
                if (!ac.beginAttempt(addr)) {
                    error(resp, 429, TOO_MANY);
                    return;
                }
                if (!ac.tryHashing()) {
                    ac.undoAttempt(addr);
                    error(resp, 429, BUSY);
                    return;
                }
                String err;
                try {
                    err = ac.changeMaster(req.getParameter("current"), req.getParameter("password"));
                } finally {
                    ac.doneHashing();
                }
                if (err != null && err.startsWith("The current")) {
                    error(resp, 401, err);
                    return;
                }
                if (err != null && !AccessControl.isSaveWarning(err)) {
                    ac.undoAttempt(addr);   // the current password was right; the new one wasn't
                    error(resp, 400, err);
                    return;
                }
                ac.clearFailures(addr);
                logger.info("Quake II: master password changed (other admin logins ended)");
                // Every admin session ended with the old password: this browser gets a new one
                setCookie(req, resp, ADMIN_COOKIE, ac.createAdminSession(), AccessControl.adminSessionSeconds(), "Strict");
                ok(resp, err);
                return;
            }
            case "settings": {
                AccessControl.Settings st = new AccessControl.Settings();
                try {
                    st.maxGames = Integer.parseInt(String.valueOf(req.getParameter("maxGames")).trim());
                    st.idleMinutes = Integer.parseInt(String.valueOf(req.getParameter("idleMinutes")).trim());
                    String storage = req.getParameter("playerStorageMB");
                    st.playerStorageMB = storage == null ? ac.getSettings().playerStorageMB : Integer.parseInt(storage.trim());
                    String kept = req.getParameter("savesKeptDays");   // 0: forever
                    st.savesKeptDays = kept == null ? ac.getSettings().savesKeptDays : Integer.parseInt(kept.trim());
                } catch (NumberFormatException e) {
                    error(resp, 400, "Max games, the idle timeout, player storage and the days saves are kept must be whole numbers.");
                    return;
                }
                boolean required = "true".equals(req.getParameter("playRequired"));
                String playPw = req.getParameter("playPassword");
                // Everything checked before anything is saved
                String bad = AccessControl.checkSettings(st);
                if (bad == null && required) {
                    bad = AccessControl.checkPlay(playPw == null ? null : playPw.trim());
                }
                if (bad == null && playPw != null && playPw.length() > AccessControl.MAX_PASSWORD_LENGTH) {
                    bad = "The play password is too long.";
                }
                if (bad != null) {
                    error(resp, 400, bad);
                    return;
                }
                String err = ac.updateSettings(st);
                if (err != null && !AccessControl.isSaveWarning(err)) {
                    error(resp, 400, err);
                    return;
                }
                m.applySettings();
                String perr = ac.updatePlay(required, playPw);
                if (perr != null && !AccessControl.isSaveWarning(perr)) {
                    error(resp, 400, perr);
                    return;
                }
                logger.info("Quake II: admin settings saved (max games {}, idle timeout {} min, saves kept {}, play password {})",
                        st.maxGames, st.idleMinutes, st.savesKeptDays == 0 ? "forever" : st.savesKeptDays + " days",
                        ac.isPlayRequired() ? "on" : "off");
                m.sweepPlayers();   // a shorter time applies now
                // Game events as tags: when the page sends them (and the gateway has them)
                GameTags tags = m.reports() == null ? null : m.reports().tags();
                String terr = null;
                if (tags != null && req.getParameter("tagsEnabled") != null) {
                    terr = tags.update("true".equals(req.getParameter("tagsEnabled")), "true".equals(req.getParameter("tagNames")));
                }
                ok(resp, err != null ? err : perr != null ? perr : terr);
                return;
            }
            case "generate":
                json(resp, 200, "{\"password\":" + Json.string(ac.generatePlayPassword()) + "}");
                return;
            default:
                resp.sendError(404);
        }
    }

    private static void ok(HttpServletResponse resp, String warning) throws IOException {
        json(resp, 200, warning == null ? "{\"ok\":true}" : "{\"ok\":true,\"warning\":" + Json.string(warning) + "}");
    }

    private static void error(HttpServletResponse resp, int status, String msg) throws IOException {
        json(resp, status, "{\"error\":" + Json.string(msg) + "}");
    }

    /** A logo from user-lib/quake2/branding/, only one the start page lists. */
    private static void serveBranding(Quake2Module m, String name, HttpServletResponse resp) throws IOException {
        java.io.File f = m == null ? null : m.brandingFile(name);
        if (f == null || !f.isFile()) {
            resp.sendError(404);
            return;
        }
        String n = name.toLowerCase(java.util.Locale.ROOT);
        resp.setContentType(n.endsWith(".svg") ? "image/svg+xml" : n.endsWith(".png") ? "image/png" : "image/jpeg");
        resp.setHeader("Cache-Control", "public, max-age=86400");
        if (n.endsWith(".svg")) {
            resp.setHeader("Content-Security-Policy", "script-src 'none'");   // an SVG opened on its own runs no script
        }
        resp.setContentLengthLong(f.length());
        try (OutputStream out = resp.getOutputStream()) {
            java.nio.file.Files.copy(f.toPath(), out);
        }
    }

    /**
     * This browser's id, from its cookie; with a response, a new browser gets one (a random id,
     * nothing personal: it only tells this browser's games from others').
     */
    static String browserId(HttpServletRequest req, HttpServletResponse resp) {
        jakarta.servlet.http.Cookie[] cookies = req.getCookies();
        if (cookies != null) {
            for (jakarta.servlet.http.Cookie c : cookies) {
                if (BROWSER_COOKIE.equals(c.getName()) && BROWSER_ID.matcher(c.getValue()).matches()) {
                    return c.getValue();
                }
            }
        }
        if (resp == null) {
            return null;
        }
        byte[] b = new byte[16];
        RANDOM.nextBytes(b);
        StringBuilder id = new StringBuilder();
        for (byte x : b) {
            id.append(String.format("%02x", x));
        }
        resp.addHeader("Set-Cookie", BROWSER_COOKIE + "=" + id + "; Path=/system; Max-Age=315360000; HttpOnly; SameSite=Lax"
                + (isSecure(req) ? "; Secure" : ""));
        return id.toString();
    }

    /**
     * A POST from this gateway's own pages: its Origin (when sent) is where the browser addressed
     * this gateway (the Host header, or behind a trusted proxy its X-Forwarded-Host:
     * ConnectionLog.sameHost), port and all.
     */
    static boolean isSameOrigin(HttpServletRequest req) {
        String origin = req.getHeader("Origin");
        if (origin == null || origin.isEmpty()) {
            return true;
        }
        try {
            String authority = java.net.URI.create(origin).getRawAuthority();
            Quake2Module m = GatewayHook.getModule();
            if (m != null) {
                return m.connections().sameHost(req, authority);
            }
            String host = req.getHeader("Host");
            return authority != null && authority.equalsIgnoreCase(host);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static int clamp(String v, int min, int max, int dflt) {
        try {
            return Math.max(min, Math.min(max, Integer.parseInt(v)));
        } catch (RuntimeException e) {
            return dflt;
        }
    }

    /** A license text, from the jar (the list is on the licenses page). */
    private static void serveLicense(String name, HttpServletResponse resp) throws IOException {
        if (!LICENSE_NAME.matcher(name).matches()) {
            resp.sendError(404);
            return;
        }
        try (InputStream in = Quake2Servlet.class.getResourceAsStream("/licenses/" + name)) {
            if (in == null) {
                resp.sendError(404);
                return;
            }
            resp.setContentType("text/plain; charset=UTF-8");
            resp.setHeader("Cache-Control", "public, max-age=86400");
            try (OutputStream out = resp.getOutputStream()) {
                in.transferTo(out);
            }
        }
    }

    /** The pages' images and scripts, from the jar. */
    private static void serveStatic(String name, HttpServletResponse resp) throws IOException {
        if (!STATIC_NAME.matcher(name).matches()) {
            resp.sendError(404);
            return;
        }
        try (InputStream in = Quake2Servlet.class.getResourceAsStream("/static/" + name)) {
            if (in == null) {
                resp.sendError(404);
                return;
            }
            if (name.endsWith(".jpg")) {
                resp.setContentType("image/jpeg");
                resp.setHeader("Cache-Control", "public, max-age=86400");
            } else {
                resp.setContentType("text/javascript; charset=UTF-8");
                resp.setHeader("Cache-Control", "no-cache");
            }
            try (OutputStream out = resp.getOutputStream()) {
                in.transferTo(out);
            }
        }
    }

    /** The browser client's files, from the jar; the pages get the gateway's settings. */
    /** A client file as served: its bytes, gzipped, and its ETag (read once from the jar). */
    private static final class ClientFile {
        final byte[] raw, gzip;
        final String etag, type;

        ClientFile(byte[] raw, byte[] gzip, String etag, String type) {
            this.raw = raw;
            this.gzip = gzip;
            this.etag = etag;
            this.type = type;
        }
    }

    private static final java.util.Map<String, ClientFile> CLIENT_FILES = new java.util.concurrent.ConcurrentHashMap<>();

    private static ClientFile clientFile(String name) throws IOException {
        ClientFile c = CLIENT_FILES.get(name);
        if (c != null) {
            return c;
        }
        byte[] raw;
        try (InputStream in = Quake2Servlet.class.getResourceAsStream("/client/" + name)) {
            if (in == null) {
                return null;
            }
            raw = in.readAllBytes();
        }
        if (name.endsWith(".html")) {
            String page = new String(raw, StandardCharsets.UTF_8).replaceFirst("<head>", "<head>" + PAGE_CONFIG);
            Extension x = GatewayHook.extension();
            if (x != null) {   // a build with an extension (the demo build): its script too
                int end = page.lastIndexOf("</body>");
                if (end >= 0) {
                    page = page.substring(0, end) + x.playPageExtra() + page.substring(end);
                }
            }
            raw = page.getBytes(StandardCharsets.UTF_8);
        }
        java.io.ByteArrayOutputStream z = new java.io.ByteArrayOutputStream(raw.length / 2);
        try (java.util.zip.GZIPOutputStream gz = new java.util.zip.GZIPOutputStream(z)) {
            gz.write(raw);
        }
        String etag;
        try {
            byte[] h = java.security.MessageDigest.getInstance("SHA-256").digest(raw);
            StringBuilder hex = new StringBuilder("\"");
            for (int i = 0; i < 12; i++) {
                hex.append(String.format("%02x", h[i]));
            }
            etag = hex.append('"').toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
        String type = name.endsWith(".html") ? "text/html; charset=UTF-8" : name.endsWith(".wasm") ? "application/wasm"
                : name.endsWith(".js") ? "text/javascript; charset=UTF-8" : "application/json";
        c = new ClientFile(raw, z.toByteArray(), etag, type);
        CLIENT_FILES.put(name, c);
        return c;
    }

    /**
     * The browser client's files, from the jar: kept in memory once read, sent gzipped to browsers
     * that take it (the .wasm is about a third of its size), and answered 304 when the browser's
     * copy is current, so a returning browser downloads nothing. The browser revalidates every time
     * (no-cache), so a new module build is picked up at once.
     */
    private static void client(String name, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if (!CLIENT_FILE.matcher(name).matches()) {
            resp.sendError(404);
            return;
        }
        ClientFile c = clientFile(name);
        if (c == null) {
            resp.sendError(404);
            return;
        }
        resp.setHeader("Cache-Control", "no-cache");
        resp.setHeader("ETag", c.etag);
        resp.setHeader("Vary", "Accept-Encoding");
        String inm = req.getHeader("If-None-Match");
        if (inm != null && (inm.contains(c.etag) || inm.trim().equals("*"))) {
            resp.setStatus(304);
            return;
        }
        String ae = req.getHeader("Accept-Encoding");
        boolean gzip = ae != null && ae.toLowerCase(java.util.Locale.ROOT).contains("gzip");
        byte[] body = gzip ? c.gzip : c.raw;
        resp.setContentType(c.type);
        if (gzip) {
            resp.setHeader("Content-Encoding", "gzip");
        }
        resp.setContentLength(body.length);
        try (OutputStream out = resp.getOutputStream()) {
            out.write(body);
        }
    }

    /** The game data for client/q2data.js and the browser check. */
    private static void data(Quake2Module m, String name, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if (m == null) {
            resp.sendError(503);
            return;
        }
        // The game data is the gateway owner's copy of Quake II: with a play password, only for
        // browsers that have it (the play page's requests carry the pass)
        if (!playAllowed(m, req)) {
            resp.sendError(401);
            return;
        }
        switch (name) {
            case "session.json": {
                // The map this session's game is on, for the first packs to fetch; the start map
                // for a new game
                GameServers games = m.games();
                String id = req.getParameter("session");
                GameServer g = games != null && id != null && SESSION.matcher(id).matches() ? games.find(id) : null;
                // (a game still starting: the map it starts on, or its save's)
                String map = g != null && !g.map().isEmpty() ? g.map() : g != null ? g.startMap() : null;
                json(resp, 200, "{\"map\":" + (map != null ? Json.string(map) : "null") + ",\"game\":"
                        + Json.string(g != null ? g.game() : "baseq2") + ",\"mode\":"
                        + Json.string(g != null ? g.mode().name().toLowerCase(java.util.Locale.ROOT) : "single")
                        + ",\"keepsSaves\":" + (g == null || g.keepsSaves()) + "}");
                return;
            }
            case "saves.json": {
                // The saves of this browser's game, for the client's Load and Save menus
                GameServers games = m.games();
                String id = req.getParameter("session");
                GameServer g = games != null && id != null && SESSION.matcher(id).matches() ? games.find(id) : null;
                String browser = browserId(req, null);
                resp.setHeader("Cache-Control", "no-store");
                json(resp, 200, g != null && browser != null && browser.equals(g.owner()) ? g.savesJson() : "{\"saves\":{}}");
                return;
            }
            case "probe": {
                int n = 0;
                try {
                    n = Math.max(0, Math.min(PROBE_MAX, Integer.parseInt(req.getParameter("bytes"))));
                } catch (RuntimeException e) {
                    // none
                }
                resp.setHeader("Cache-Control", "no-store");
                resp.setContentType("application/octet-stream");
                resp.setContentLength(n);
                try (OutputStream out = resp.getOutputStream()) {
                    out.write(PROBE, 0, n);
                }
                return;
            }
            default:
                break;
        }
        boolean manifest = name.equals("manifest.json");
        boolean music = MUSIC.matcher(name).matches();
        if (!manifest && !music && !CINEMATIC.matcher(name).matches() && !PACK.matcher(name).matches()) {
            resp.sendError(404);
            return;
        }
        Path f = m.packs().resolve(name);
        if (!Files.isRegularFile(f)) {
            resp.sendError(m.status().equals("ready") ? 404 : 503);
            return;
        }
        resp.setHeader("Cache-Control", "private, no-cache");
        resp.setContentType(manifest ? "application/json" : music ? "audio/ogg" : "application/octet-stream");
        resp.setContentLengthLong(Files.size(f));
        try (OutputStream out = resp.getOutputStream()) {
            if (manifest) {
                Files.copy(f, out);
            } else {
                m.metrics().serve(f, name, out);
            }
        } catch (IOException e) {
            logger.debug("Quake II: sending {} ended early: {}", name, e.getMessage());
        }
    }

    /** Path after "/quake2/", without a trailing slash. */
    private static String route(HttpServletRequest req) {
        String p = req.getPathInfo();
        if (p == null) {
            return "";
        }
        if (p.startsWith("/quake2")) {
            p = p.substring("/quake2".length());
        }
        while (p.startsWith("/")) {
            p = p.substring(1);
        }
        while (p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        return p;
    }

    private static void html(HttpServletResponse resp, String body) throws IOException {
        html(resp, body, "no-store");
    }

    private static void html(HttpServletResponse resp, String body, String cache) throws IOException {
        resp.setContentType("text/html; charset=UTF-8");
        resp.setHeader("Cache-Control", cache);
        resp.getWriter().write(body);
    }

    private static void json(HttpServletResponse resp, int status, String body) throws IOException {
        resp.setStatus(status);
        resp.setContentType("application/json; charset=UTF-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.getWriter().write(body);
    }
}
