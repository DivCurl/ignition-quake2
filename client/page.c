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
 *
 * page.c -- calls from the page into the browser client.
 */

#include <emscripten.h>
#include "client/header/client.h"

/* Runs console commands, as typed at the console (the page's controls, and tests) */
EMSCRIPTEN_KEEPALIVE
void q2_cmd(const char *text)
{
	Cbuf_AddText(text);
	Cbuf_AddText("\n");
}

/* The game wants the mouse captured now: in play, not in the menu or the console, nor while a
   level loads (CL_UpdateWindowedMouse turns windowed_mouse off then, and SDL lets the pointer go)
   (client/play.js: its "Click to capture the mouse" hint) */
EMSCRIPTEN_KEEPALIVE
int q2_wants_mouse(void)
{
	return Cvar_VariableValue("windowed_mouse") != 0;
}

void CL_WriteConfiguration(void);
void wasm_sync_fs(void);	/* backends/wasm/syncfs.c */

/*
 * The player's settings and binds (config.cfg): the engine only writes them when it shuts
 * down, which a closing tab never does. The page writes them every few seconds and keeps them in
 * the browser when they changed (client/play.js); a sync started as the page closes may not finish.
 */

/* Where config.cfg is */
EMSCRIPTEN_KEEPALIVE
const char *q2_config_path(void)
{
	static char path[MAX_OSPATH];

	Com_sprintf(path, sizeof(path), "%s/config.cfg", FS_Gamedir());
	return path;
}

/* Writes config.cfg (the page compares it with what the browser keeps) */
EMSCRIPTEN_KEEPALIVE
void q2_write_config(void)
{
	CL_WriteConfiguration();
}

/* Writes config.cfg and keeps it in the browser (IndexedDB) now */
EMSCRIPTEN_KEEPALIVE
void q2_save_config(void)
{
	CL_WriteConfiguration();
	wasm_sync_fs();
}

/*
 * save and load (patch 09 puts this in place of the server's own): the
 * game is on the gateway, which saves into the player's folder (the
 * engine's sv_headless.c), so they go there. The page then fetches the
 * saves' names again, for the Load and Save menus (client/play.js).
 */
void HL_ForwardSaveLoad(void)
{
	if (cls.state < ca_connected)
	{
		Com_Printf("Not in a game.\n");
		return;
	}

	Cmd_ForwardToServer();
	EM_ASM({ if (Module.q2savesChanged) Module.q2savesChanged(); });
}
