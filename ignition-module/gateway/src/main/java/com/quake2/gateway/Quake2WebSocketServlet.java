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

import com.quake2.headless.GameServer;
import com.quake2.headless.GameServers;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.eclipse.jetty.ee10.websocket.server.JettyWebSocketServlet;
import org.eclipse.jetty.ee10.websocket.server.JettyWebSocketServletFactory;
import org.eclipse.jetty.websocket.api.Callback;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketClose;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketError;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketMessage;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketOpen;
import org.eclipse.jetty.websocket.api.annotations.WebSocket;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * /system/quake2-ws?session=GAME&amp;renderer=R: one WebSocket per play page, each binary message
 * one Quake II packet, both ways (client/q2ws.js and net_websocket.c in the browser). The page joins
 * its game, started from the start page; only the browser that started it may (its cookie). Text
 * messages "ping:T" are answered "pong:T", for the play page's round trip; "diag:on" says the page
 * has the Player bar's Diagnostics on, so the game logs its stalls; "fps:N,N,..." are the page's
 * frame rates, a second each, while it shows a level (for the Metrics page's history). Each page in
 * a game is a session in the Metrics page's history and a connection in the admin's log.
 */
public class Quake2WebSocketServlet extends JettyWebSocketServlet {

    private static final Logger logger = LoggerFactory.getLogger("Quake2.WebSocket");
    private static final Pattern SESSION = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    /**
     * Ignition's addServlet() wraps requests in HttpServletRequestWrapper; Jetty 12's WebSocket
     * upgrade needs the raw request to reach the HTTP channel.
     */
    @Override
    protected void service(HttpServletRequest req, HttpServletResponse resp) throws IOException, ServletException {
        HttpServletRequest unwrapped = req;
        while (unwrapped instanceof HttpServletRequestWrapper) {
            unwrapped = (HttpServletRequest) ((HttpServletRequestWrapper) unwrapped).getRequest();
        }
        super.service(unwrapped, resp);
    }

    @Override
    protected void configure(JettyWebSocketServletFactory factory) {
        // The page pings every 2 s from the start (also while its first map's data downloads, and
        // the game runs on in a hidden tab), so a quiet socket is a dead one: a laptop asleep, a
        // dropped Wi-Fi. Not shorter: a hidden tab's timers may be held back a minute
        factory.setIdleTimeout(Duration.ofMinutes(3));
        // Quake II's packets are under 1400 bytes (GameServer drops longer ones); the page's texts short
        factory.setMaxBinaryMessageSize(4096);
        factory.setMaxTextMessageSize(256);
        factory.setCreator((req, resp) -> {
            HttpServletRequest http = req.getHttpServletRequest();
            // Only this gateway's own pages (a page on another site of the same host would carry
            // the browser's cookie, and could take over its game)
            if (!Quake2Servlet.isSameOrigin(http)) {
                try {
                    resp.sendForbidden("Not from this gateway's pages");
                } catch (java.io.IOException e) {
                    // refused either way
                }
                return null;
            }
            String id = http.getParameter("session");
            String renderer = http.getParameter("renderer");
            Quake2Module mod = GatewayHook.getModule();
            Handler h = new Handler(id != null && SESSION.matcher(id).matches() ? id : null,
                    "soft".equals(renderer) ? "soft" : "gles3", Quake2Servlet.browserId(http, null),
                    mod != null && Quake2Servlet.playAllowed(mod, http));
            if (mod != null) {   // for the connection log: where from, and who (a sign-in's name)
                h.where = mod.connections().where(http);
                Players.Info me = Quake2Servlet.signedIn(mod, http);
                h.signedName = me == null ? null : me.name;
            }
            return h;
        });
    }

    @WebSocket
    public static class Handler implements GameServer.Sink {
        private final String gameId, renderer, browser;
        private final boolean playAllowed;
        private volatile Session ws;
        private volatile GameServer.Link link;
        /** Packets handed to Jetty and not yet sent */
        private final AtomicInteger unsent = new AtomicInteger();
        private volatile boolean behind;
        private volatile long lastPong, lastFps;
        /** Where the page connected from and its sign-in name; its session and connection (null: none) */
        volatile ConnectionLog.Where where;
        volatile String signedName;
        private volatile String session, logged;

        private void fellBehind(Session s) {
            if (!behind) {
                behind = true;
                logger.debug("Quake II: a page of game {} fell {} messages behind; closed", gameId, MAX_UNSENT);
                s.close(1013, "The connection fell too far behind. Reload to go back in.", Callback.NOOP);
                unlink();   // now, not after the close handshake a page that doesn't read may never finish
            }
        }
        /** Most of a minute of the game's updates (10 a second, and the replies to the page's own) */
        private static final int MAX_UNSENT = 512;

        Handler(String gameId, String renderer, String browser, boolean playAllowed) {
            this.gameId = gameId;
            this.renderer = renderer;
            this.browser = browser;
            this.playAllowed = playAllowed;
        }

        @OnWebSocketOpen
        public void onOpen(Session session) {
            ws = session;
            Quake2Module m = GatewayHook.getModule();
            GameServers games = m != null ? m.games() : null;
            GameServer g = games != null && gameId != null ? games.find(gameId) : null;
            if (games == null) {
                close("The games aren't ready yet (" + (m == null ? "module not running" : m.status()) + ")");
            } else if (g == null || g.ended()) {
                close("This game has ended. Start a new one from the start page.");
            } else if (g.owner() != null && !g.owner().equals(browser)) {
                close("This game belongs to another browser. Start your own from the start page.");
            } else if (g.mode() != GameServer.Mode.SINGLE && (!playAllowed || browser == null)) {
                close("Join this match from the start page.");
            } else {
                link = g.attach(this, renderer, browser);
                if (link == null) {
                    close(g.closing() ? "This game has ended. Start a new one from the start page."
                            : "Too many browsers have joined this match. Join another, or host one, from the start page.");
                    return;
                }
                logger.debug("Quake II: a page joined game {} as {} ({})", g.id(), link.address(), renderer);
                GameReports reports = m.reports();
                if (reports != null) {   // whose name the game event tags may give this address (null: anonymous)
                    reports.linked(g.id(), link.address(), signedName);
                }
                Extension x = GatewayHook.extension();
                if (x != null && browser != null) {   // a build with an extension (the demo build's featured player)
                    x.linked(g.id(), browser, link.address());
                }
                record(m, g);
            }
        }

        /** The page is in the game: a session for the Metrics page, a connection in the admin's log. */
        private void record(Quake2Module m, GameServer g) {
            String key = (browser != null ? browser : "page-" + System.identityHashCode(this)) + ":" + g.id();
            m.usage().linked(key);
            session = key;
            if (where != null) {
                boolean single = g.mode() == GameServer.Mode.SINGLE;
                // Single player: the player the game is for (signed in), else Anonymous. A match:
                // the sign-in name, or the name typed to join it
                String name = single ? g.player() : signedName != null ? signedName : g.joinedName(browser);
                boolean signed = single ? g.player() != null : signedName != null;
                String mode = single ? g.game() : g.game().equals("ctf") ? "ctf"
                        : g.mode() == GameServer.Mode.COOP ? "coop" : "deathmatch";
                String map = g.map().isEmpty() ? g.startMap() : g.map();
                logged = m.connections().opened(browser, name, signed, g.id(), single ? "single" : "match", mode, map, where);
            }
            if (link == null) {   // closed meanwhile
                unlink();
            }
        }

        /**
         * A packet from the game to this page. Called on the game's thread: never waits. Jetty
         * queues what the network hasn't taken yet without a limit, so a page that stops reading
         * would hold ever more of the gateway's memory: past {@link #MAX_UNSENT} the socket closes
         * (1013, try again later), and the page offers a reload.
         */
        @Override
        public void send(byte[] packet) {
            Session s = ws;
            if (s == null || !s.isOpen()) {
                return;
            }
            if (unsent.incrementAndGet() > MAX_UNSENT) {
                unsent.decrementAndGet();
                fellBehind(s);
                return;
            }
            s.sendBinary(ByteBuffer.wrap(packet), Callback.from(unsent::decrementAndGet, x -> unsent.decrementAndGet()));
        }

        /** The game ended, or another page took it over: the page shows why. */
        @Override
        public void close(String reason) {
            Session s = ws;
            if (s != null && s.isOpen()) {
                s.close(4000, reason, Callback.NOOP);
            }
        }

        @OnWebSocketMessage
        public void onText(String message) {
            Session s = ws;
            if (s != null && message != null && message.startsWith("ping:") && message.length() < 40) {
                // The page pings every 2 s: more often is ignored. Counted with the packets, so a
                // client that pings and never reads is closed as one that falls behind
                long now = System.nanoTime();
                if (now - lastPong < 250_000_000L) {
                    return;
                }
                lastPong = now;
                if (unsent.incrementAndGet() > MAX_UNSENT) {
                    unsent.decrementAndGet();
                    fellBehind(s);
                    return;
                }
                s.sendText("pong:" + message.substring(5), Callback.from(unsent::decrementAndGet, x -> unsent.decrementAndGet()));
            } else if (message != null && message.startsWith("fps:") && message.length() <= 80) {
                // The page's frame rates, a second each, about every 5 s while it shows a level
                long now = System.nanoTime();
                Quake2Module m = GatewayHook.getModule();
                if (link == null || m == null || now - lastFps < 3_000_000_000L) {
                    return;
                }
                lastFps = now;
                String[] parts = message.substring(4).split(",", 11);
                for (int i = 0; i < Math.min(10, parts.length); i++) {
                    try {
                        int f = Integer.parseInt(parts[i].trim());
                        if (f > 0 && f <= 1000) {
                            m.history().fps(f);
                        }
                    } catch (NumberFormatException e) {
                        // not a number: skipped
                    }
                }
            } else if ("diag:on".equals(message)) {
                // The Player bar's Diagnostics: the game logs its stalls while this page is linked
                GameServer.Link l = link;
                if (l != null) {
                    l.diagnostics(true);
                }
            }
        }

        @OnWebSocketMessage
        public void onBinary(ByteBuffer payload, Callback callback) {
            GameServer.Link l = link;
            if (l != null) {
                byte[] data = new byte[payload.remaining()];
                payload.get(data);
                l.fromClient(data);
            }
            callback.succeed();
        }

        @OnWebSocketClose
        public void onClose(int status, String reason) {
            unlink();
        }

        @OnWebSocketError
        public void onError(Throwable cause) {
            logger.debug("Quake II WebSocket error: {}", cause.getMessage());
            unlink();
        }

        private void unlink() {
            GameServer.Link l = link;
            link = null;
            if (l != null) {
                l.close();
            }
            String s = session, c = logged;
            session = null;
            logged = null;
            Quake2Module m = GatewayHook.getModule();
            if (m != null) {
                if (s != null) {
                    m.usage().unlinked(s);
                }
                if (c != null) {
                    m.connections().closed(c);
                }
            }
        }
    }
}
