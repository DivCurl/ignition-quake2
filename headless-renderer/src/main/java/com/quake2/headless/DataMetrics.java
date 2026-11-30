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

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Measures how the game data reaches the browsers, so its delivery can be tuned from numbers.
 *
 * <p>The gateway's side: for each pack, requests, bytes served, the time spent reading it from
 * disk and the time spent sending it (which is mostly the network, and the browser's pace), and
 * how many downloads run at once. The browser's side: the reports client/q2data.js posts (each
 * pack's source and timing, the time to the first frame, map loads and waits, the frame rate),
 * kept as they come.
 *
 * <p>{@link #json()} gives a snapshot for a dashboard or a health endpoint. With a log file,
 * every pack served and every browser report is also appended to it as one JSON line, for
 * analysis later; it rotates at 16 MB, keeping one older file.
 */
public final class DataMetrics {

    /** Browser reports larger than this are refused. */
    public static final int MAX_REPORT_BYTES = 256 * 1024;

    private static final int KEEP_REPORTS = 50;
    /** The log's size before it rotates (two files at most) */
    static final long MAX_LOG_BYTES = 16L * 1048576;
    private static final int BUFFER = 64 * 1024;

    /** One pack's counters. */
    static final class Pack {
        final AtomicLong requests = new AtomicLong(), bytes = new AtomicLong();
        final AtomicLong readNanos = new AtomicLong(), sendNanos = new AtomicLong();
    }

    private final Map<String, Pack> packs = new ConcurrentHashMap<>();
    private final AtomicInteger inProgress = new AtomicInteger();
    private final AtomicInteger peakInProgress = new AtomicInteger();
    private final AtomicLong reports = new AtomicLong();
    private final Deque<String> recentReports = new ArrayDeque<>();
    private final Path log;
    private final long started = System.currentTimeMillis();

    /** @param log the JSON lines log to append to, or null for none */
    public DataMetrics(Path log) throws IOException {
        this.log = log;
        if (log != null && log.getParent() != null) {
            Files.createDirectories(log.getParent());
        }
    }

    /**
     * Sends a file, measuring it. Disk reads and network writes are timed separately: a slow
     * client shows as send time, a slow disk as read time.
     */
    public void serve(Path file, String name, OutputStream out) throws IOException {
        int now = inProgress.incrementAndGet();
        peakInProgress.accumulateAndGet(now, Math::max);
        long read = 0, send = 0, bytes = 0;
        long t0 = System.nanoTime();
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buf = new byte[BUFFER];
            for (;;) {
                long a = System.nanoTime();
                int n = in.read(buf);
                long b = System.nanoTime();
                read += b - a;
                if (n < 0) {
                    break;
                }
                out.write(buf, 0, n);
                send += System.nanoTime() - b;
                bytes += n;
            }
            out.flush();
        } finally {
            inProgress.decrementAndGet();
            Pack p = packs.computeIfAbsent(name, k -> new Pack());
            p.requests.incrementAndGet();
            p.bytes.addAndGet(bytes);
            p.readNanos.addAndGet(read);
            p.sendNanos.addAndGet(send);
            double ms = (System.nanoTime() - t0) / 1e6;
            log(String.format(Locale.ROOT,
                    "{\"t\":\"%s\",\"type\":\"pack\",\"path\":%s,\"bytes\":%d,\"ms\":%.1f,\"readMs\":%.1f,\"sendMs\":%.1f,\"mbps\":%.1f,\"concurrent\":%d}",
                    Instant.now(), quote(name), bytes, ms, read / 1e6, send / 1e6,
                    ms > 0 ? bytes * 8 / 1000.0 / ms : 0, now));
        }
    }

    /**
     * A browser's report (client/q2data.js's metrics, as JSON). Kept as sent: it is checked to
     * be one JSON object of a sane size, not parsed.
     *
     * @return false when refused
     */
    public boolean clientReport(String json, String from) {
        String s = json == null ? "" : json.trim();
        if (s.length() > MAX_REPORT_BYTES || !s.startsWith("{") || !s.endsWith("}")) {
            return false;
        }
        s = s.replace('\n', ' ').replace('\r', ' ');
        reports.incrementAndGet();
        String line = "{\"t\":\"" + Instant.now() + "\",\"type\":\"client\",\"from\":" + quote(from) + ",\"report\":" + s + "}";
        synchronized (recentReports) {
            recentReports.addLast(line);
            while (recentReports.size() > KEEP_REPORTS) {
                recentReports.removeFirst();
            }
        }
        log(line);
        return true;
    }

    /** Bytes of game data served so far. */
    public long bytesServed() {
        long n = 0;
        for (Pack p : packs.values()) {
            n += p.bytes.get();
        }
        return n;
    }

    /** Downloads running now. */
    public int inProgress() {
        return inProgress.get();
    }

    /** A snapshot: totals and per-pack counters, without the browsers' reports. */
    public String json() {
        return json(false);
    }

    /**
     * A snapshot: totals, per-pack counters and, withReports, the latest browser reports (which
     * hold the browsers' addresses and user agents: not for public pages).
     */
    public String json(boolean withReports) {
        long requests = 0, bytes = 0, read = 0, send = 0;
        StringBuilder per = new StringBuilder();
        for (Map.Entry<String, Pack> e : new TreeMap<>(packs).entrySet()) {
            Pack p = e.getValue();
            requests += p.requests.get();
            bytes += p.bytes.get();
            read += p.readNanos.get();
            send += p.sendNanos.get();
            per.append(per.length() == 0 ? "" : ",").append(String.format(Locale.ROOT,
                    "%s:{\"requests\":%d,\"bytes\":%d,\"readMs\":%.1f,\"sendMs\":%.1f}",
                    quote(e.getKey()), p.requests.get(), p.bytes.get(), p.readNanos.get() / 1e6, p.sendNanos.get() / 1e6));
        }
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.ROOT,
                "{\"since\":\"%s\",\"requests\":%d,\"bytes\":%d,\"readMs\":%.1f,\"sendMs\":%.1f,\"inProgress\":%d,\"peakInProgress\":%d,\"reports\":%d,",
                Instant.ofEpochMilli(started), requests, bytes, read / 1e6, send / 1e6,
                inProgress.get(), peakInProgress.get(), reports.get()));
        sb.append("\"packs\":{").append(per).append('}');
        if (withReports) {
            sb.append(",\"recentReports\":[");
            synchronized (recentReports) {
                sb.append(String.join(",", recentReports));
            }
            sb.append(']');
        }
        return sb.append('}').toString();
    }

    private void log(String line) {
        if (log == null) {
            return;
        }
        synchronized (this) {
            try {
                // Kept to two files: at the limit, the log becomes NAME.1 (replacing the older one)
                if (Files.isRegularFile(log) && Files.size(log) > MAX_LOG_BYTES) {
                    Files.move(log, log.resolveSibling(log.getFileName() + ".1"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (IOException e) {
                System.err.println("DataMetrics: could not rotate " + log + ": " + e);
            }
            try (Writer w = Files.newBufferedWriter(log, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                w.write(line);
                w.write('\n');
            } catch (IOException e) {
                System.err.println("DataMetrics: could not write " + log + ": " + e);
            }
        }
    }

    /** A JSON string. */
    static String quote(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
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
}
