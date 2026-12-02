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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import jakarta.servlet.http.HttpServletRequest;
import java.io.File;
import java.lang.reflect.Proxy;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** The connection log's reading of a reverse proxy's headers: addresses and the same-origin check. */
public class ConnectionLogTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final String PROXY = "172.31.250.10";
    private static final String CLIENT = "198.51.100.4";

    /** The tests' clock: 2026-01-01 00:00 UTC, moved on by hand. */
    private final AtomicLong now = new AtomicLong(1_767_225_600_000L);
    private File dir;

    /** A log that trusts PROXY, on the tests' clock with no timer. */
    private ConnectionLog log() throws Exception {
        dir = tmp.newFolder("connections");
        ConnectionLog log = reopen();
        assertNull(log.update(30, PROXY));
        return log;
    }

    /** The same folder's log again, as after a restart. */
    private ConnectionLog reopen() {
        return new ConnectionLog(new File(dir, "log"), new File(dir, "settings.properties"), ZoneId.of("UTC"), now::get, false);
    }

    /** A request with these headers ("Name: value" each, a name may repeat) from this address. */
    private static HttpServletRequest request(String remote, String... headers) {
        return (HttpServletRequest) Proxy.newProxyInstance(ConnectionLogTest.class.getClassLoader(),
                new Class<?>[] {HttpServletRequest.class}, (proxy, method, args) -> {
                    List<String> values = new ArrayList<>();
                    if (args != null && args.length == 1 && args[0] instanceof String) {
                        for (String h : headers) {
                            int colon = h.indexOf(':');
                            if (h.substring(0, colon).equalsIgnoreCase((String) args[0])) {
                                values.add(h.substring(colon + 1).trim());
                            }
                        }
                    }
                    switch (method.getName()) {
                        case "getRemoteAddr":
                            return remote;
                        case "getHeader":
                            return values.isEmpty() ? null : values.get(0);
                        case "getHeaders":
                            return Collections.enumeration(values);
                        default:
                            return null;
                    }
                });
    }

    @Test
    public void theSameOriginCheckBelievesOnlyTrustedProxies() throws Exception {
        try (ConnectionLog log = log()) {
            // Straight to the gateway: the Host header, port and all
            assertTrue(log.sameHost(request(CLIENT, "Host: gw.example:8088"), "gw.example:8088"));
            assertTrue(log.sameHost(request(CLIENT, "Host: GW.example:8088"), "gw.example:8088"));
            assertFalse(log.sameHost(request(CLIENT, "Host: gw.example"), "gw.example:8088"));
            assertFalse(log.sameHost(request(CLIENT, "Host: gw.example:8088"), "evil.example"));
            assertFalse(log.sameHost(request(CLIENT, "Host: gw.example:8088"), null));
            // nginx's default rewrites Host to its upstream: X-Forwarded-Host, from the trusted proxy only
            assertTrue(log.sameHost(request(PROXY, "Host: gateway:8088", "X-Forwarded-Host: gw.example:18106"), "gw.example:18106"));
            assertTrue(log.sameHost(request(PROXY, "Host: gateway:8088", "X-Forwarded-Host: gw.example"), "gw.example"));
            assertFalse(log.sameHost(request(CLIENT, "Host: gateway:8088", "X-Forwarded-Host: gw.example:18106"), "gw.example:18106"));
            assertFalse(log.sameHost(request(CLIENT, "Host: gateway:8088", "X-Forwarded-Host: gw.example"), "gw.example:18106"));
            // The nearest proxy's X-Forwarded-Host counts (the last), not one a client put first
            assertFalse(log.sameHost(request(PROXY, "Host: gateway:8088", "X-Forwarded-Host: evil.example, gw.example:18106"), "evil.example"));
            assertFalse(log.sameHost(request(PROXY, "Host: gateway:8088", "X-Forwarded-Host: evil.example",
                    "X-Forwarded-Host: gw.example:18106"), "evil.example"));
            assertTrue(log.sameHost(request(PROXY, "Host: gateway:8088", "X-Forwarded-Host: evil.example",
                    "X-Forwarded-Host: gw.example:18106"), "gw.example:18106"));
            // A host without a port is the default port: an origin on another port of that host
            // (another site on the same name) isn't this gateway, whoever sends the header
            assertTrue(log.sameHost(request(PROXY, "Host: gw.example"), "gw.example"));
            assertFalse(log.sameHost(request(PROXY, "Host: gw.example"), "gw.example:18106"));
            assertFalse(log.sameHost(request(PROXY, "Host: gw.example"), "gw.example:8443"));
            assertFalse(log.sameHost(request(PROXY, "Host: [2001:db8::5]"), "[2001:db8::5]:18106"));
            assertFalse(log.sameHost(request(PROXY, "Host: gateway:8088", "X-Forwarded-Host: gw.example"), "gw.example:8443"));
            assertFalse(log.sameHost(request(CLIENT, "Host: gw.example"), "gw.example:18106"));
            assertFalse(log.sameHost(request(PROXY, "Host: gw.example"), "evil.example:18106"));
            assertFalse(log.sameHost(request(PROXY, "Host: gw.example:8088"), "gw.example:18106"));
            assertFalse(log.sameHost(request(PROXY, "Host: [2001:db8::5]:8088"), "[2001:db8::5]:18106"));
        }
    }

    @Test
    public void addressesComeFromTrustedProxiesOnly() throws Exception {
        try (ConnectionLog log = log()) {
            // The trusted proxy's X-Forwarded-For, every line joined and read from the right
            assertEquals("192.0.2.22", log.address(request(PROXY, "X-Forwarded-For: 192.0.2.22")));
            assertEquals("192.0.2.22", log.address(request(PROXY, "X-Forwarded-For: 6.6.6.6", "X-Forwarded-For: 192.0.2.22")));
            ConnectionLog.Where w = log.where(request(PROXY, "X-Forwarded-For: 6.6.6.6, 192.0.2.22"));
            assertEquals("192.0.2.22", w.addr);
            assertEquals(PROXY, w.via);
            // Anyone else's is ignored
            assertEquals(CLIENT, log.address(request(CLIENT, "X-Forwarded-For: 6.6.6.6")));
        }
    }

    @Test
    public void aLongForgedLineCantHideTheProxysOwnLine() throws Exception {
        try (ConnectionLog log = log()) {
            // A proxy that adds its own line after the client's (HAProxy's option forwardfor): a
            // client line past 4 KB must not push the proxy's line out
            String forged = "X-Forwarded-For: " + "203.0.113.9, ".repeat(320) + "203.0.113.77";
            assertEquals(CLIENT, log.address(request(PROXY, forged, "X-Forwarded-For: " + CLIENT)));
            // One long line with the proxy's entry appended at its end (nginx)
            assertEquals(CLIENT, log.address(request(PROXY, forged + ", " + CLIENT)));
            // A long chain of trusted hops is cut between hops, never inside one ("172.31.250.10"
            // must not become "72.31.250.10"), wherever the cut falls
            for (int k = 0; k < 15; k++) {
                assertEquals(PROXY, log.address(request(PROXY, "X-Forwarded-For: " + (PROXY + ",").repeat(320) + " ".repeat(k) + PROXY)));
            }
        }
    }

    @Test(timeout = 2000)
    public void aLongUserAgentIsCheap() {
        // The Safari pattern once backtracked quadratically over a long run of digits
        String digits = "1".repeat(50_000);
        ConnectionLog.browser("x Version/" + digits + "x");
        ConnectionLog.browser("Mozilla/5.0 Version/" + digits + "x");
        ConnectionLog.browser("Mozilla/5.0 " + "Version/1".repeat(20_000));
    }

    @Test
    public void browsersAreNamed() {
        assertEquals("Safari 17 \u00b7 macOS", ConnectionLog.browser("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) "
                + "AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4.1 Safari/605.1.15"));
        assertEquals("Safari 17 \u00b7 iOS", ConnectionLog.browser("Mozilla/5.0 (iPhone; CPU iPhone OS 17_4 like Mac OS X) "
                + "AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 Mobile/15E148 Safari/604.1"));
        assertEquals("Chrome 142 \u00b7 Windows", ConnectionLog.browser("Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36"));
        assertEquals("Edge 142 \u00b7 Windows", ConnectionLog.browser("Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36 Edg/142.0.0.0"));
        assertEquals("Firefox 145 \u00b7 Linux", ConnectionLog.browser("Mozilla/5.0 (X11; Linux x86_64; rv:145.0) Gecko/20100101 Firefox/145.0"));
        assertEquals("Other (curl 8.9)", ConnectionLog.browser("curl/8.9.1"));
        assertEquals("Other", ConnectionLog.browser(null));
    }

    /** n start page visits, each a new browser, from address addr. */
    private static void visits(ConnectionLog log, String addr, int n, int[] serial) {
        ConnectionLog.Where w = log.where(addr, null, "Mozilla/5.0");
        for (int i = 0; i < n; i++) {
            log.visit(String.format("%032x", serial[0]++), w, null);
        }
    }

    private static String game(ConnectionLog log, String browser) {
        return log.opened(browser, "Ann", false, "game-" + browser, "single", "baseq2", "base1", log.where("192.0.2.200", null, "Mozilla/5.0"));
    }

    @Test
    public void visitsCantCrowdOutGames() throws Exception {
        int[] serial = {0};
        try (ConnectionLog log = log()) {
            // Visits held open (5 minutes each) up to their own cap: games are still recorded
            for (int a = 0; a < 10; a++) {
                visits(log, "198.51.100." + a, ConnectionLog.ADDRESS_VISITS, serial);
            }
            long refused = log.refused();
            visits(log, "198.51.100.50", 1, serial);
            assertEquals(refused + 1, log.refused());
            assertTrue(game(log, "b1") != null);
            // The day's visits used up: games are still recorded
            for (int a = 10; a < 40 && log.refused() == refused + 1; a++) {
                now.addAndGet(ConnectionLog.VISIT_MS + 1000);
                log.sweep();
                visits(log, "198.51.100." + a, ConnectionLog.ADDRESS_VISITS, serial);
            }
            assertTrue(log.refused() > refused + 1);
            assertTrue(game(log, "b2") != null);
        }
        // And after a restart, which counts the day from its file
        try (ConnectionLog log = reopen()) {
            long refused = log.refused();
            visits(log, "198.51.100.99", 1, serial);
            assertEquals(refused + 1, log.refused());
            assertTrue(game(log, "b3") != null);
        }
    }

    @Test
    public void anIpv6NetworkSharesOneVisitBudget() throws Exception {
        int[] serial = {0};
        try (ConnectionLog log = log()) {
            visits(log, "2001:db8:0:1::1", ConnectionLog.ADDRESS_VISITS, serial);
            visits(log, "2001:db8:0:1::2", 1, serial);
            assertEquals(1, log.refused());
            visits(log, "2001:db8:0:2::1", 1, serial);
            assertEquals(1, log.refused());
        }
    }

    @Test
    public void everyoneIsNeverATrustedProxy() throws Exception {
        try (ConnectionLog log = log()) {
            for (String all : new String[] {"0.0.0.0/0", "::/0", "10.0.0.0/0", "10.20.0.5, 0.0.0.0/0"}) {
                assertTrue(all, log.update(30, all) != null);
            }
            assertNull(log.update(30, "10.20.0.5, 10.30.0.0/16"));
            assertNull(log.update(30, PROXY));
        }
    }
}
