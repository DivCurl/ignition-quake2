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
 * data_gate.c -- the browser client starts before all the game data has
 * arrived (client/q2data.js keeps downloading packs during play). Two
 * things follow:
 *
 *   - A pack that arrives after start-up is mounted with q2_mount_pack().
 *   - Before the client loads a map, it waits until that map's packs are in
 *     (patches/06-wait-for-map-data.patch): HL_DeferPrecache() holds the
 *     precache step back, the loading screen stays up, and HL_ClientFrame()
 *     carries on from the main loop once the page says the map is ready.
 *
 * It also tells the page when the client enters and leaves a map, and how many
 * frames it has drawn, for the page's metrics (time to the first frame, level
 * change times, frame rate).
 */

#include <emscripten.h>
#include <malloc.h>
#include "client/header/client.h"

qboolean FS_AddPackFile(const char *path);
void CL_RequestNextDownload(void);

extern void *fs_searchPaths;	/* filesystem.c: set once the file system is up */

/* The page answers: are all of this map's packs in and mounted? (no loader: always) */
EM_JS(int, hl_js_map_ready, (const char *map), {
	var f = Module.q2dataMapReady;
	return f ? (f(UTF8ToString(map)) ? 1 : 0) : 1;
});

EM_JS(void, hl_js_waiting, (const char *map, int waiting), {
	var f = Module.q2dataWaiting;
	if (f) f(UTF8ToString(map), waiting !== 0);
});

/* The client entered (active 1) or left (0) a map */
EM_JS(void, hl_js_state, (int active, const char *map), {
	var f = Module.q2dataState;
	if (f) f(active !== 0, UTF8ToString(map));
});

static qboolean hl_pending;
static qboolean hl_active;
static char hl_map[MAX_QPATH];

/* "maps/base2.bsp" -> "base2" */
static void HL_CurrentMap(char *out, size_t size)
{
	const char *s = cl.configstrings[CS_MODELS + 1];
	const char *slash = strrchr(s, '/');
	char *dot;

	Q_strlcpy(out, slash ? slash + 1 : s, size);
	dot = strrchr(out, '.');

	if (dot)
	{
		*dot = '\0';
	}
}

/* Called by CL_Precache_f: true to hold the precache step until the map's data is in */
qboolean HL_DeferPrecache(void)
{
	HL_CurrentMap(hl_map, sizeof(hl_map));

	if (!hl_map[0] || hl_js_map_ready(hl_map))
	{
		return false;
	}

	hl_pending = true;
	Com_Printf("Waiting for %s's game data to download...\n", hl_map);
	hl_js_waiting(hl_map, 1);
	return true;
}

/* Tells the page when the client enters or leaves a map */
static void HL_TrackState(void)
{
	qboolean active = (cls.state == ca_active);
	char map[MAX_QPATH];

	if (active == hl_active)
	{
		return;
	}

	hl_active = active;
	HL_CurrentMap(map, sizeof(map));
	hl_js_state(active, map);

	/* The map's music, if it isn't playing: on a first visit its track downloads after the map's
	   packs, so it may arrive while the map loads, after the engine looked for it and before the
	   client is in the map, when q2_music_arrived doesn't start it */
	if (active && OGG_Status() == STOP && atoi(cl.configstrings[CS_CDTRACK]) > 0)
	{
		OGG_InitTrackList();
		OGG_PlayTrack(cl.configstrings[CS_CDTRACK], true, true);
	}
}

/*
 * Once, at the first client frame (default.cfg, yq2.cfg and config.cfg have run): a config.cfg
 * that unbinds everything and binds nothing would leave the game deaf to the keyboard. The play
 * page up to 0.9.1 could keep one (it wrote the config again after a quit from the menu, once the
 * engine had freed its binds), so the defaults are bound again.
 */
static void HL_CheckBinds(void)
{
	static qboolean checked;
	int k;

	if (checked)
	{
		return;
	}

	checked = true;

	for (k = 0; k < K_LAST; k++)
	{
		if (keybindings[k] && keybindings[k][0])
		{
			return;
		}
	}

	Com_Printf("No keys are bound: binding the defaults again.\n");
	Cbuf_AddText("exec default.cfg\nexec yq2.cfg\n");
}

/* Called every client frame: tracks the client's state for the page, and carries
   on with a held precache step once the map's data is in */
void HL_ClientFrame(void)
{
	HL_CheckBinds();
	HL_TrackState();

	if (!hl_pending)
	{
		return;
	}

	if (cls.state != ca_connected)
	{
		hl_pending = false;	/* disconnected or moved on */
		hl_js_waiting(hl_map, 0);
		return;
	}

	if (hl_js_map_ready(hl_map))
	{
		hl_pending = false;
		hl_js_waiting(hl_map, 0);
		CL_RequestNextDownload();
	}
}

/* For the page: mount a pack that arrived after start-up. 1 when mounted. */
EMSCRIPTEN_KEEPALIVE
int q2_mount_pack(const char *path)
{
	if (!FS_AddPackFile(path))
	{
		Com_Printf("Couldn't mount %s\n", path);
		return 0;
	}

	return 1;
}

/* For the page: 1 once the engine's file system is up (packs written before then are found by
   its own scan, packs written after it need q2_mount_pack) */
EMSCRIPTEN_KEEPALIVE
int q2_fs_ready(void)
{
	return fs_searchPaths != NULL;
}

/* For the page: frames drawn so far (its frame rate measurement) */
EMSCRIPTEN_KEEPALIVE
int q2_frame_count(void)
{
	return cls.framecount;
}

/* For the page's metrics: the heap in use, in bytes (models, textures' copies, sounds) */
EMSCRIPTEN_KEEPALIVE
int q2_heap_used(void)
{
	struct mallinfo mi = mallinfo();
	return (int)mi.uordblks;
}

void OGG_InitTrackList(void);
void OGG_PlayTrack(const char *track, qboolean cdtrack, qboolean immediate);

/*
 * For the page: a music track has arrived in /baseq2/music/ (client/q2data.js). The engine looks
 * for its tracks only at start-up, so it looks again; if it is the current map's track (current:
 * the page knows which file each map plays, a mission pack's CD tracks mapped to the
 * re-release's), it starts playing. Later maps find it in the list as they load.
 */
EMSCRIPTEN_KEEPALIVE
void q2_music_arrived(int current)
{
	/* Before the file system is up the engine isn't ready to look; its own
	   start-up scan finds the track then */
	if (fs_searchPaths == NULL)
	{
		return;
	}

	OGG_InitTrackList();

	if (current && cls.state == ca_active && atoi(cl.configstrings[CS_CDTRACK]) > 0)
	{
		OGG_PlayTrack(cl.configstrings[CS_CDTRACK], true, true);
	}
}
