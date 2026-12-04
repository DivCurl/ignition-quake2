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

import com.dylibso.chicory.compiler.InterpreterFallback;
import com.dylibso.chicory.compiler.MachineFactoryCompiler;
import com.dylibso.chicory.runtime.ExportFunction;
import com.dylibso.chicory.runtime.HostFunction;
import com.dylibso.chicory.runtime.ImportValues;
import com.dylibso.chicory.runtime.Instance;
import com.dylibso.chicory.runtime.InterpreterMachine;
import com.dylibso.chicory.runtime.Machine;
import com.dylibso.chicory.runtime.Memory;
import com.dylibso.chicory.wasi.WasiOptions;
import com.dylibso.chicory.wasi.WasiPreview1;
import com.dylibso.chicory.wasm.Parser;
import com.dylibso.chicory.wasm.WasmModule;
import com.dylibso.chicory.wasm.types.FunctionType;
import com.dylibso.chicory.wasm.types.ValType;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import java.util.function.Function;

/**
 * One Quake II engine: an instance of {@code quake2.wasm} (Yamagi Quake II with its software
 * renderer and the baseq2 game, built by scripts/build-engine.sh; {@code quake2-xatrix.wasm} and
 * so on for the mission packs' and CTF's game code) with its own linear memory, so engines in the
 * same JVM share no state.
 *
 * <p>Not thread-safe: create, drive and close an engine on a single thread. A fatal engine error
 * ({@code Sys_Error}) surfaces as {@link com.dylibso.chicory.wasi.WasiExitException} from the
 * call that hit it and ends only this engine.
 */
public final class Quake2Engine implements AutoCloseable {

    /** Guest path where the game data folder (the one holding {@code baseq2/}) is mounted. */
    public static final String GUEST_DATADIR = "/quake2";
    /** Guest path of the player's writable folder (Yamagi's home dir), when {@link Config#userdir} is set. */
    public static final String GUEST_USERDIR = "/user";

    /** The games: baseq2, and the mission packs' and CTF's, each an engine module of its own. */
    public static final List<String> GAMES = List.of("baseq2", "xatrix", "rogue", "ctf");

    /** The parsed and compiled engine module. Build once per JVM and share between engines. */
    public static final class Program {
        final WasmModule module;
        final Function<Instance, Machine> machineFactory;
        final boolean compiled;
        final String game;

        private Program(WasmModule module, Function<Instance, Machine> machineFactory, boolean compiled, String game) {
            this.module = module;
            this.machineFactory = machineFactory;
            this.compiled = compiled;
            this.game = game;
        }

        /**
         * Loads {@code quake2.wasm} (baseq2) from the classpath (packaged by the headless-renderer build).
         *
         * @param compile true to translate the module to JVM bytecode (the interpreter is only
         *                useful for debugging)
         */
        public static Program fromClasspath(boolean compile) throws IOException {
            return fromClasspath("baseq2", compile);
        }

        /** Loads a game's engine from the classpath: {@code quake2.wasm} for baseq2, else {@code quake2-GAME.wasm}. */
        public static Program fromClasspath(String game, boolean compile) throws IOException {
            String name = resource(game);
            try (InputStream in = Quake2Engine.class.getResourceAsStream("/" + name)) {
                if (in == null) {
                    throw new IOException(name + " not on the classpath; run scripts/build-engine.sh before the Maven build");
                }
                return of(Parser.parse(in), compile, game);
            }
        }

        /** True if the game's engine is on the classpath. */
        public static boolean available(String game) {
            return GAMES.contains(game) && Quake2Engine.class.getResource("/" + resource(game)) != null;
        }

        private static String resource(String game) {
            return game.equals("baseq2") ? "quake2.wasm" : "quake2-" + game + ".wasm";
        }

        public static Program fromFile(Path wasm, boolean compile) {
            return of(Parser.parse(wasm), compile, "baseq2");
        }

        private static Program of(WasmModule module, boolean compile, String game) {
            Function<Instance, Machine> factory = compile
                    ? MachineFactoryCompiler.builder(module).withInterpreterFallback(InterpreterFallback.WARN).compile()
                    : InterpreterMachine::new;
            return new Program(module, factory, compile, game);
        }

        public boolean isCompiled() {
            return compiled;
        }

        /** The game linked in ("baseq2", "xatrix" ...); an engine runs with it as its game folder. */
        public String game() {
            return game;
        }
    }

    /** Engine settings. {@code basedir} is the host folder that holds {@code baseq2/}. */
    public static final class Config {
        public Path basedir;
        public int width = 640;
        public int height = 480;
        /** Engine command line after the program name, e.g. {@code +map base1}. */
        public List<String> args = new ArrayList<>();
        /**
         * Optional writable folder for this player (Yamagi's home dir): config, saves and
         * screenshots go to {@code <userdir>/<game>/}, which is also searched first. Without it
         * the engine writes nothing.
         */
        public Path userdir;
        /** Where the engine's non-loopback packets go; {@link Quake2Net#NONE} drops them. */
        public Quake2Net net = Quake2Net.NONE;
        public OutputStream stdout = OutputStream.nullOutputStream();
        public OutputStream stderr = OutputStream.nullOutputStream();
    }

    private final WasiPreview1 wasi;
    private final Instance instance;
    private final Memory memory;
    private final ExportFunction fnFrame, fnFramebuffer, fnWidth, fnHeight, fnClState, fnTimedemoFrames, fnSvMap, fnSvClientState, fnSvReport;
    private final ExportFunction fnKey, fnChar, fnMouse, fnCmd, fnAlloc, fnFree;

    private final ExportFunction fnSvLoads;

    public Quake2Engine(Program program, Config config) {
        List<String> argv = new ArrayList<>();
        argv.add("quake2");
        if (!program.game.equals("baseq2")) {
            // The game folder matching the game code linked in (its data, saves and config)
            argv.addAll(List.of("+set", "game", program.game));
        }
        // The software renderer at the host's size (vid_headless.c forces the size anyway)
        argv.add("+set");
        argv.add("vid_renderer");
        argv.add("soft");
        argv.add("+set");
        argv.add("r_mode");
        argv.add("-1");
        argv.add("+set");
        argv.add("r_customwidth");
        argv.add(Integer.toString(config.width));
        argv.add("+set");
        argv.add("r_customheight");
        argv.add(Integer.toString(config.height));
        argv.add("+set");
        argv.add("vid_fullscreen");
        argv.add("0");
        argv.addAll(config.args);
        WasiOptions.Builder ob = WasiOptions.builder()
                .withStdout(config.stdout)
                .withStderr(config.stderr)
                .withArguments(argv)
                .withDirectory(GUEST_DATADIR, config.basedir.toAbsolutePath().normalize())
                .withThrowOnExit0(true);   // "quit" (Sys_Quit) ends the engine like an error does
        if (config.userdir != null) {
            ob.withDirectory(GUEST_USERDIR, config.userdir.toAbsolutePath().normalize());
        }
        WasiPreview1 w = WasiPreview1.builder().withOptions(ob.build()).build();
        try {
            instance = Instance.builder(program.module)
                    .withImportValues(ImportValues.builder().addFunction(w.toHostFunctions())
                            .addFunction(netFunctions(config.net))
                            .addFunction(fsList(config.basedir, config.userdir)).build())
                    .withMachineFactory(program.machineFactory)
                    .withStart(false)
                    .build();
            memory = instance.memory();
            instance.export("_initialize").apply();
            instance.export("q2_init").apply(config.width, config.height);
        } catch (RuntimeException | Error e) {
            w.close();
            throw e;
        }
        wasi = w;
        fnFrame = instance.export("q2_frame");
        fnFramebuffer = instance.export("q2_framebuffer");
        fnWidth = instance.export("q2_width");
        fnHeight = instance.export("q2_height");
        fnClState = instance.export("q2_cl_state");
        fnTimedemoFrames = instance.export("q2_timedemo_frames");
        fnSvMap = instance.export("q2_sv_map");
        fnSvClientState = instance.export("q2_sv_client_state");
        fnSvReport = instance.export("q2_sv_report");
        fnKey = instance.export("q2_key");
        fnChar = instance.export("q2_char");
        fnMouse = instance.export("q2_mouse");
        fnCmd = instance.export("q2_cmd");
        fnAlloc = instance.export("q2_alloc");
        fnFree = instance.export("q2_free");
        fnSvLoads = instance.export("q2_sv_loads");
    }

    /**
     * Runs the engine for the real time elapsed since the last call. Returns the number of frames
     * presented so far, which only advances when a frame was rendered (outside a timedemo the
     * engine caps rendering at vid_maxfps).
     */
    public int frame() {
        return (int) fnFrame.apply()[0];
    }

    /** Client connection state: 0 uninitialized, 1 disconnected, 2 connecting, 3 connected, 4 active. */
    public int clientState() {
        return (int) fnClState.apply()[0];
    }

    /** The map this engine's server is on ("base1"), or "" when it runs no server. */
    public String serverMap() {
        return memory.readCString((int) fnSvMap.apply()[0]);
    }

    /**
     * The single player's loads of a save so far (asked by their browser client), times 2, plus 1
     * when the last one was the autosave ("save0", the level as it began).
     */
    public int serverLoads() {
        return (int) fnSvLoads.apply()[0];
    }

    /** The server's first player slot: -1 no server, 0 free, 1 zombie, 2 connected (loading), 3 in the game. */
    public int serverClientState() {
        return (int) fnSvClientState.apply()[0];
    }

    /**
     * The server's game as text, for the gateway (engine/g_headless.c has the format): the level,
     * the players, monsters near them, and the deaths since the last call, which this takes. "" while
     * no level runs.
     */
    public String serverReport() {
        return memory.readCString((int) fnSvReport.apply()[0]);
    }

    /** Frames counted so far by a running timedemo ({@code timedemo 1}), 0 otherwise. */
    public int timedemoFrames() {
        return (int) fnTimedemoFrames.apply()[0];
    }

    /** Key event with a Quake II key code (keyboard.h: ASCII for printable keys, K_* for the rest). */
    public void key(int q2Key, boolean down) {
        fnKey.apply(q2Key, down ? 1 : 0);
    }

    /** A typed character, for the console and text fields. */
    public void typed(int ch) {
        fnChar.apply(ch);
    }

    /** Mouse movement in pixels, added up until the engine's next frame. */
    public void mouse(int dx, int dy) {
        fnMouse.apply(dx, dy);
    }

    /** Appends console text; a command runs on the next frame. A newline is added if missing. */
    public void command(String text) {
        String line = text.endsWith("\n") ? text : text + "\n";
        byte[] bytes = (line + "\0").getBytes(StandardCharsets.ISO_8859_1);
        int ptr = (int) fnAlloc.apply(bytes.length)[0];
        try {
            memory.write(ptr, bytes);
            fnCmd.apply(ptr);
        } finally {
            fnFree.apply(ptr);
        }
    }

    /** Frame width; 0 until the renderer has set its video mode. */
    public int width() {
        return (int) fnWidth.apply()[0];
    }

    public int height() {
        return (int) fnHeight.apply()[0];
    }

    /**
     * Copies the current frame into {@code dst} as packed 0xRRGGBB ints ({@code width*height}, no
     * padding), the layout of {@link java.awt.image.BufferedImage#TYPE_INT_RGB}. Returns false
     * when there is no frame yet.
     */
    public boolean readFrame(int[] dst) {
        int ptr = (int) fnFramebuffer.apply()[0];
        int n = width() * height();
        if (ptr == 0 || n == 0 || dst.length < n) {
            return false;
        }
        // B G R A bytes in memory: a little-endian int reads as 0xAARRGGBB
        ByteBuffer.wrap(memory.readBytes(ptr, n * 4)).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(dst, 0, n);
        for (int i = 0; i < n; i++) {
            dst[i] &= 0xFFFFFF;
        }
        return true;
    }

    /** Size of this engine's linear memory in bytes. */
    public long memoryBytes() {
        return memory.pages() * 65536L;
    }

    /**
     * Shuts the engine down as "quit" does, which writes config.cfg, without exiting. Call before
     * {@link #close()} when ending a game that is still running.
     */
    public void shutdown() {
        instance.export("q2_shutdown").apply();
    }

    @Override
    public void close() {
        wasi.close();
    }

    /** The "q2_net" imports of engine/net_headless.c, bound to a network. */
    private static HostFunction[] netFunctions(Quake2Net net) {
        return new HostFunction[] {
            new HostFunction("q2_net", "send", sig(5, false), (inst, a) -> {
                byte[] data = inst.memory().readBytes((int) a[3], (int) a[4]);
                net.send((int) a[0], (int) a[1], (int) a[2], data);
                return null;
            }),
            new HostFunction("q2_net", "recv", sig(4, true), (inst, a) -> {
                Quake2Net.Packet p = net.receive((int) a[0]);
                if (p == null) {
                    return new long[] {0};
                }
                int n = Math.min(p.data.length, (int) a[2]);   // longer packets are cut short, as recvfrom does
                Memory m = inst.memory();
                m.write((int) a[1], p.data, 0, n);
                m.writeI32((int) a[3], p.ip);
                m.writeI32((int) a[3] + 4, p.port);
                return new long[] {n};
            }),
        };
    }

    /**
     * The "q2_fs" "list" import of engine/sys_headless.c: a guest directory's names, for hosts
     * where WASI's fd_readdir fails (Chicory on Windows). Arguments: the path, its length, a buffer
     * and its size. Writes the names, each ending in a NUL, if they fit, and returns the size they
     * need; -1 if the path isn't a directory under one of the two mounts.
     */
    private static HostFunction fsList(Path basedir, Path userdir) {
        Path data = basedir.toAbsolutePath().normalize();
        Path user = userdir != null ? userdir.toAbsolutePath().normalize() : null;
        return new HostFunction("q2_fs", "list", sig(4, true), (inst, a) -> {
            Memory m = inst.memory();
            Path dir = hostPath(m.readString((int) a[0], (int) a[1], StandardCharsets.UTF_8), data, user);
            if (dir == null || !Files.isDirectory(dir)) {
                return new long[] {-1};
            }
            ByteArrayOutputStream names = new ByteArrayOutputStream();
            try (Stream<Path> s = Files.list(dir)) {
                for (Path p : (Iterable<Path>) s::iterator) {
                    names.writeBytes(p.getFileName().toString().getBytes(StandardCharsets.UTF_8));
                    names.write(0);
                }
            } catch (IOException e) {
                return new long[] {-1};
            }
            if (names.size() <= (int) a[3]) {
                m.write((int) a[2], names.toByteArray());
            }
            return new long[] {names.size()};
        });
    }

    /** A guest path's host path, through the mounts; null outside them. */
    static Path hostPath(String guest, Path data, Path user) {
        Path root;
        String rest;
        if (guest.equals(GUEST_DATADIR) || guest.startsWith(GUEST_DATADIR + "/")) {
            root = data;
            rest = guest.substring(GUEST_DATADIR.length());
        } else if (user != null && (guest.equals(GUEST_USERDIR) || guest.startsWith(GUEST_USERDIR + "/"))) {
            root = user;
            rest = guest.substring(GUEST_USERDIR.length());
        } else {
            return null;
        }
        rest = rest.replaceAll("^/+", "");
        Path p = rest.isEmpty() ? root : root.resolve(rest).normalize();
        return p.startsWith(root) ? p : null;
    }

    /** A function type of 32-bit ints: that many parameters, and one result or none. */
    private static FunctionType sig(int params, boolean result) {
        ValType[] p = new ValType[params];
        Arrays.fill(p, ValType.I32);
        return FunctionType.of(p, result ? new ValType[] {ValType.I32} : new ValType[0]);
    }
}
