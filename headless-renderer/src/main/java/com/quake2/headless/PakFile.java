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
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Reads a Quake II {@code .pak}: a directory of files (name, offset, size) and their bytes.
 * Names are kept in lower case, as the game looks them up.
 */
public final class PakFile {

    /** One file inside the pak. */
    public static final class Entry {
        public final PakFile pak;
        public final String name;
        public final int offset;
        public final int size;

        Entry(PakFile pak, String name, int offset, int size) {
            this.pak = pak;
            this.name = name;
            this.offset = offset;
            this.size = size;
        }

        public byte[] read() throws IOException {
            return pak.read(this);
        }
    }

    public final Path path;
    private final Map<String, Entry> entries = new LinkedHashMap<>();

    /** Fills buf from the file at pos (a single read may return less), then flips it for reading. */
    private void readFully(FileChannel ch, ByteBuffer buf, long pos) throws IOException {
        while (buf.hasRemaining()) {
            int n = ch.read(buf, pos);
            if (n < 0) {
                throw new IOException(path + " is incomplete (it ends early)");
            }
            pos += n;
        }
        buf.flip();
    }

    public PakFile(Path path) throws IOException {
        this.path = path;
        try (FileChannel ch = FileChannel.open(path, StandardOpenOption.READ)) {
            ByteBuffer head = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
            readFully(ch, head, 0);
            if (head.getInt() != 0x4b434150) {   // "PACK"
                throw new IOException(path + " is not a pak file");
            }
            int dirOffset = head.getInt(), dirLength = head.getInt();
            if (dirOffset < 12 || dirLength < 0 || (long) dirOffset + dirLength > ch.size()) {
                throw new IOException(path + " is incomplete or damaged (its directory is past the end of the file)");
            }
            ByteBuffer dir = ByteBuffer.allocate(dirLength).order(ByteOrder.LITTLE_ENDIAN);
            readFully(ch, dir, dirOffset);
            byte[] name = new byte[56];
            for (int i = 0; i < dirLength / 64; i++) {
                dir.get(name);
                int len = 0;
                while (len < name.length && name[len] != 0) {
                    len++;
                }
                String n = new String(name, 0, len, StandardCharsets.ISO_8859_1).toLowerCase(Locale.ROOT);
                entries.put(n, new Entry(this, n, dir.getInt(), dir.getInt()));
            }
        }
    }

    public Map<String, Entry> entries() {
        return entries;
    }

    byte[] read(Entry e) throws IOException {
        try (FileChannel ch = FileChannel.open(path, StandardOpenOption.READ)) {
            ByteBuffer b = ByteBuffer.allocate(e.size);
            while (b.hasRemaining()) {
                if (ch.read(b, e.offset + b.position()) < 0) {
                    throw new IOException("short read of " + e.name + " in " + path);
                }
            }
            return b.array();
        }
    }
}
