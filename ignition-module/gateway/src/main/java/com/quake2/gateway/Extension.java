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

import com.inductiveautomation.ignition.gateway.model.GatewayContext;
import com.quake2.headless.GameServer;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;

/**
 * A part that only some builds carry, found by its class name at start ({@link #CLASS}). The
 * release build has none: its jar has no such class (the packaging scripts check), so nothing below
 * is ever called there. The demo build (Maven profile {@code demo}, docs/building.md) has one.
 */
interface Extension {

    /** The demo build's class: present in demo builds' jars only */
    String CLASS = "com.quake2.gateway.DemoExtension";

    /** At module start, after the module and its tags (tags: null when they couldn't be made). */
    void start(GatewayContext context, Quake2Module module, GameTags tags) throws Exception;

    /** At module shutdown. */
    void stop();

    /** Whether the games' reports should be taken for it now ({@link GameReports}). */
    boolean wantsReports();

    /** A game's report (its thread; never waits). */
    void report(GameServer game, GameReports.Report report);

    /** A play page's WebSocket joined a game: the browser's id and its address in the game. */
    void linked(String game, String browser, String address);

    /**
     * A request under /system/quake2/demo/ (path without that prefix). browser: the browser's id
     * or null; admin: an admin's request.
     */
    void handle(String path, boolean post, String browser, boolean admin, HttpServletRequest req, HttpServletResponse resp)
            throws IOException;

    /** HTML the play page gets before its end (a script tag), or "". */
    String playPageExtra();

    /** The build's extension, or null (always null in a release build). */
    static Extension load() {
        try {
            Class<?> c = Class.forName(CLASS, true, Extension.class.getClassLoader());
            return (Extension) c.getDeclaredConstructor().newInstance();
        } catch (ClassNotFoundException e) {
            return null;
        } catch (ReflectiveOperationException | LinkageError | ClassCastException e) {
            org.slf4j.LoggerFactory.getLogger("Quake2.Extension").warn("Quake II: {} not loaded: {}", CLASS, e.toString());
            return null;
        }
    }
}
