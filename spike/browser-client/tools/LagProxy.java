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

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Random;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * An internet link in front of a test gateway: a TCP proxy that holds every chunk of data, each
 * way, for a delay with jitter, and now and then for a stall as TCP's resend of a lost packet would.
 * The page, its downloads and its WebSocket all go through it (open the gateway at the proxy's port).
 *
 * java LagProxy.java LISTEN_PORT TARGET_HOST:PORT ROUND_TRIP_MS [JITTER_MS] [STALL_PERCENT] [STALL_MS]
 *
 * ROUND_TRIP_MS is added to the round trip (half each way); JITTER_MS more, at random, to each chunk
 * (order kept, as TCP does); STALL_PERCENT of chunks are held STALL_MS longer (default 0 and 250),
 * and the chunks behind them wait too (TCP's head-of-line blocking).
 */
public class LagProxy {
    record Chunk(long due, byte[] data, int len) { }

    public static void main(String[] a) throws Exception {
        int listen = Integer.parseInt(a[0]);
        String[] target = a[1].split(":");
        long oneWay = Long.parseLong(a[2]) / 2;
        long jitter = a.length > 3 ? Long.parseLong(a[3]) : 0;
        double stall = a.length > 4 ? Double.parseDouble(a[4]) / 100 : 0;
        long stallMs = a.length > 5 ? Long.parseLong(a[5]) : 250;
        try (ServerSocket ss = new ServerSocket()) {
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress("127.0.0.1", listen));
            System.out.printf("lag proxy on 127.0.0.1:%d -> %s: +%d ms round trip, jitter %d ms, stalls %.1f%% of %d ms%n",
                    listen, a[1], oneWay * 2, jitter, stall * 100, stallMs);
            while (true) {
                Socket client = ss.accept();
                Socket server = new Socket(target[0], Integer.parseInt(target[1]));
                client.setTcpNoDelay(true);
                server.setTcpNoDelay(true);
                pipe(client, server, oneWay, jitter, stall, stallMs);
                pipe(server, client, oneWay, jitter, stall, stallMs);
            }
        }
    }

    /** One direction: a reader stamps each chunk with when it may go on, a writer sends it then */
    static void pipe(Socket from, Socket to, long delay, long jitter, double stall, long stallMs) {
        LinkedBlockingQueue<Chunk> q = new LinkedBlockingQueue<>();
        Random rnd = new Random();
        Thread reader = new Thread(() -> {
            long last = 0;
            try (InputStream in = from.getInputStream()) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) {
                    long due = System.nanoTime() / 1_000_000 + delay + (jitter > 0 ? (long) (rnd.nextDouble() * jitter) : 0)
                            + (rnd.nextDouble() < stall ? stallMs : 0);
                    last = Math.max(last, due);   // in order, as TCP delivers
                    q.put(new Chunk(last, java.util.Arrays.copyOf(buf, n), n));
                }
            } catch (Exception e) {
                // closed
            }
            q.add(new Chunk(0, null, -1));
        });
        Thread writer = new Thread(() -> {
            try (OutputStream out = to.getOutputStream()) {
                while (true) {
                    Chunk c = q.take();
                    if (c.len() < 0) {
                        break;
                    }
                    long wait = c.due() - System.nanoTime() / 1_000_000;
                    if (wait > 0) {
                        Thread.sleep(wait);
                    }
                    out.write(c.data(), 0, c.len());
                    out.flush();
                }
            } catch (Exception e) {
                // closed
            }
            try {
                from.close();
                to.close();
            } catch (Exception e) {
                // done
            }
        });
        reader.setDaemon(true);
        writer.setDaemon(true);
        reader.start();
        writer.start();
    }
}
