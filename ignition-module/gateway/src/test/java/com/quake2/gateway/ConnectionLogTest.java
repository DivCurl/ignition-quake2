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
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** The connection log's reading of a reverse proxy's headers: addresses and the same-origin check. */
public class ConnectionLogTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final String PROXY = "172.31.250.10";
    private static final String CLIENT = "198.51.100.4";

    /** A log that trusts PROXY, on a fixed clock with no timer. */
    private ConnectionLog log() throws Exception {
        File dir = tmp.newFolder("connections");
        ConnectionLog log = new ConnectionLog(new File(dir, "log"), new File(dir, "settings.properties"),
                ZoneId.of("UTC"), () -> 1_767_225_600_000L, false);
        assertNull(log.update(30, PROXY));
        return log;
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
            assertTrue(log.sameHost(request(PROXY, "Host: gateway:8088", "X-Forwarded-Host: gw.example"), "gw.example:18106"));
            assertFalse(log.sameHost(request(CLIENT, "Host: gateway:8088", "X-Forwarded-Host: gw.example:18106"), "gw.example:18106"));
            assertFalse(log.sameHost(request(CLIENT, "Host: gateway:8088", "X-Forwarded-Host: gw.example"), "gw.example:18106"));
            // The nearest proxy's X-Forwarded-Host counts (the last), not one a client put first
            assertFalse(log.sameHost(request(PROXY, "Host: gateway:8088", "X-Forwarded-Host: evil.example, gw.example:18106"), "evil.example"));
            assertFalse(log.sameHost(request(PROXY, "Host: gateway:8088", "X-Forwarded-Host: evil.example",
                    "X-Forwarded-Host: gw.example:18106"), "evil.example"));
            assertTrue(log.sameHost(request(PROXY, "Host: gateway:8088", "X-Forwarded-Host: evil.example",
                    "X-Forwarded-Host: gw.example:18106"), "gw.example:18106"));
            // nginx's $host drops the port: believed from the trusted proxy, not from anyone else
            assertTrue(log.sameHost(request(PROXY, "Host: gw.example"), "gw.example:18106"));
            assertTrue(log.sameHost(request(PROXY, "Host: [2001:db8::5]"), "[2001:db8::5]:18106"));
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
}
