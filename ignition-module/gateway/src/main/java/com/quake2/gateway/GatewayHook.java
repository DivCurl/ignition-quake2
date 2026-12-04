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

import com.inductiveautomation.ignition.common.licensing.LicenseState;
import com.inductiveautomation.ignition.gateway.model.AbstractGatewayModuleHook;
import com.inductiveautomation.ignition.gateway.model.GatewayContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;

/**
 * Module entry point: starts {@link Quake2Module} (which prepares the game data and compiles the
 * engine in the background) and registers the page servlet at /system/quake2 and the WebSocket at
 * /system/quake2-ws.
 */
public class GatewayHook extends AbstractGatewayModuleHook {

    private static final Logger logger = LoggerFactory.getLogger("Quake2.GatewayHook");

    static final String MODULE_ID = "com.quake2.perspective";

    /** Fallback when the gateway's module list can't be read. Keep in step with module.xml. */
    private static final String MODULE_VERSION = "1.1.0";

    private GatewayContext gatewayContext;
    private static volatile GatewayContext staticContext;
    private static volatile Quake2Module module;   // static for servlet access
    private static volatile String ignitionVersion, moduleVersion;
    /** The build's extension (the demo build's), or null: a release build has none */
    private static volatile Extension extension;

    @Override
    public void setup(GatewayContext context) {
        this.gatewayContext = context;
        staticContext = context;
    }

    /** The gateway's Ignition version without the build stamp, e.g. "8.3.1". */
    public static String getIgnitionVersion() {
        String v = ignitionVersion;
        if (v == null) {
            try {
                v = withoutBuild(com.inductiveautomation.ignition.common.BundleUtil.get().getPlatformVersion().toString());
            } catch (Throwable t) {
                v = "unknown";
            }
            ignitionVersion = v;
        }
        return v;
    }

    /** This module's installed version without the build stamp, from the gateway's module list. */
    public static String getModuleVersion() {
        String v = moduleVersion;
        if (v == null) {
            v = MODULE_VERSION;
            try {
                GatewayContext ctx = staticContext;
                if (ctx != null) {
                    for (com.inductiveautomation.ignition.common.modules.ModuleInfo mi : ctx.getModuleManager().getActiveModules()) {
                        if (MODULE_ID.equals(mi.getId())) {
                            v = withoutBuild(mi.getVersion().toString());
                            moduleVersion = v;
                            break;
                        }
                    }
                }
            } catch (Throwable t) {
                // keep the compiled-in version
            }
        }
        return v;
    }

    /** "8.3.1 (b2025102109)" becomes "8.3.1"; qualifiers such as "-rc1" are kept. */
    private static String withoutBuild(String version) {
        int i = version.indexOf(" (");
        return i > 0 ? version.substring(0, i) : version;
    }

    @Override
    public void startup(LicenseState activationState) {
        logger.info("── Ignition Quake II | Mike Dillmann (DivCurl) ──");
        logger.info("Quake II module startup BEGIN");

        try {
            // The game data and the module's own files live in <gateway user-lib>/quake2/,
            // wherever the gateway is installed (Docker, Linux, Windows, macOS).
            File dir = new File(gatewayContext.getSystemManager().getUserLibDir(), "quake2");
            module = new Quake2Module(dir);
            logger.info("Quake II: game data folder {}; preparing in the background", dir);
        } catch (Exception e) {
            // Log but don't rethrow: the gateway stays up; /system/quake2/health shows the error.
            logger.error("Quake II: module init failed, games unavailable: {}", e.getMessage(), e);
        }

        // The games' reports, and the matches' events as tags in [GameQuake2]: off until the admin
        // turns them on (Admin Settings)
        Quake2Module m = module;
        if (m != null) {
            GameReports reports = new GameReports(m);
            try {
                GameTags tags = new GameTags(gatewayContext, new File(m.dir(), "game-tags.properties"));
                tags.start();
                reports.tags(tags);
            } catch (Exception | LinkageError e) {
                logger.error("Quake II: game event tags unavailable: {}", e.toString(), e);
            }
            m.reports(reports);

            // An extension only some builds carry (the demo build's); a release build has none
            Extension x = Extension.load();
            if (x != null) {
                try {
                    x.start(gatewayContext, m, reports.tags());
                    extension = x;
                } catch (Exception | LinkageError e) {
                    logger.error("Quake II: extension {} failed to start: {}", x.getClass().getSimpleName(), e.toString(), e);
                }
            }
            reports.start();
        }

        try {
            gatewayContext.getWebResourceManager().addServlet("quake2", Quake2Servlet.class);
            logger.info("Quake II: servlet registered at /system/quake2");
        } catch (Exception e) {
            logger.error("Quake II: failed to register the quake2 servlet", e);
        }

        try {
            gatewayContext.getWebResourceManager().addServlet("quake2-ws", Quake2WebSocketServlet.class);
            logger.info("Quake II: WebSocket registered at /system/quake2-ws");
        } catch (Exception e) {
            logger.error("Quake II: failed to register the WebSocket servlet", e);
        }

        logger.info("Quake II module startup COMPLETE");
    }

    @Override
    public void shutdown() {
        logger.info("Quake II module shutdown BEGIN");
        Extension x = extension;
        extension = null;
        if (x != null) {
            try {
                x.stop();
            } catch (Exception e) {
                logger.warn("Quake II: error stopping the extension", e);
            }
        }
        Quake2Module m = module;
        module = null;
        if (m != null) {
            try {
                m.shutdown();
            } catch (Exception e) {
                logger.warn("Quake II: error shutting down", e);
            }
        }
        for (String name : new String[] {"quake2", "quake2-ws"}) {
            try {
                gatewayContext.getWebResourceManager().removeServlet(name);
            } catch (Exception e) {
                logger.warn("Quake II: error removing servlet {}", name, e);
            }
        }
        logger.info("Quake II module shutdown COMPLETE");
    }

    @Override
    public boolean isFreeModule() {
        return true;
    }

    /** The build's extension, or null (always, in a release build). */
    static Extension extension() {
        return extension;
    }

    /** The module's state, or null if startup failed or the module isn't running. */
    public static Quake2Module getModule() {
        return module;
    }
}
