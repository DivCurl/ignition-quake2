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

/**
 * The network an engine sends its non-loopback packets to (engine/net_headless.c, the
 * {@code q2_net} imports). Called on the engine's thread, between and during its frames.
 *
 * <p>Addresses are IPv4, packed {@code a.b.c.d} into an int as {@code 0xaabbccdd}; ports are in
 * host order. {@code sock} is Quake II's {@code NS_CLIENT} (0) or {@code NS_SERVER} (1).
 */
public interface Quake2Net {

    int NS_CLIENT = 0;
    int NS_SERVER = 1;

    /** A packet received by an engine. */
    final class Packet {
        public final int ip;
        public final int port;
        public final byte[] data;

        public Packet(int ip, int port, byte[] data) {
            this.ip = ip;
            this.port = port;
            this.data = data;
        }
    }

    /** The engine sends a packet ({@code ip} -1 for broadcast). */
    void send(int sock, int ip, int port, byte[] data);

    /** The next packet for the engine's socket, or null when there is none. */
    Packet receive(int sock);

    /** No network: packets are dropped and none arrive. */
    Quake2Net NONE = new Quake2Net() {
        @Override
        public void send(int sock, int ip, int port, byte[] data) {
        }

        @Override
        public Packet receive(int sock) {
            return null;
        }
    };

    static String format(int ip, int port) {
        return ((ip >>> 24) & 255) + "." + ((ip >>> 16) & 255) + "." + ((ip >>> 8) & 255) + "." + (ip & 255) + ":" + port;
    }
}
