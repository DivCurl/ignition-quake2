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
 * static_modules.c -- the renderer and the game (baseq2) are linked into the
 * client instead of loaded as Emscripten side modules. The loader (Qwasm2's
 * port) asks dlopen/dlsym for them by name; scripts/build-client.sh links with
 * --wrap so those calls land here.
 *
 * Each client build holds one renderer (HL_RENDERER: gles3 in index.html, soft
 * in soft.html), as a page's canvas can't change its WebGL context. Choosing
 * the other one in the video menu saves the settings and reloads the page as
 * the other build (HL_SwitchRenderer, called by patches/07), which reconnects
 * to the same game on the gateway.
 */

#include <string.h>
#include <emscripten.h>
#include "client/vid/header/ref.h"

#ifndef HL_RENDERER
#define HL_RENDERER "gles3"
#endif

#define HL_REF_LIB "ref_" HL_RENDERER ".wasm"

void CL_WriteConfiguration(void);
void Com_Printf(const char *fmt, ...);

refexport_t GetRefAPI(refimport_t imp);
void *GetGameAPI(void *import);

qboolean __real_Sys_IsFile(const char *path);

static const char *base_name(const char *path)
{
	const char *b = strrchr(path, '/');
	return b ? b + 1 : path;
}

void *__wrap_dlopen(const char *name, int flags)
{
	const char *b;

	if (!name)
	{
		return NULL;
	}

	b = base_name(name);

	if (!strcmp(b, HL_REF_LIB))
	{
		return (void *)1;
	}

	if (!strcmp(b, "game_baseq2.wasm"))
	{
		return (void *)2;
	}

	return NULL;
}

void *__wrap_dlsym(void *handle, const char *sym)
{
	if (handle == (void *)1 && !strcmp(sym, "GetRefAPI"))
	{
		return (void *)GetRefAPI;
	}

	if (handle == (void *)2 && !strcmp(sym, "GetGameAPI"))
	{
		return (void *)GetGameAPI;
	}

	return NULL;
}

int __wrap_dlclose(void *handle)
{
	return 0;
}

char *__wrap_dlerror(void)
{
	return "not in this static build";
}

/* vid.c checks that a renderer library exists before loading it */
qboolean __wrap_Sys_IsFile(const char *path)
{
	if (!strcmp(base_name(path), HL_REF_LIB))
	{
		return true;
	}

	return __real_Sys_IsFile(path);
}

/* Saves the settings to the browser, then loads the other build's page (client/renderer.js) */
EM_JS(void, hl_js_switch_renderer, (const char *renderer), {
	var to = UTF8ToString(renderer);
	FS.syncfs(false, function (err) {
		if (err) console.warn('Could not save the settings before switching renderers: ' + err);
		if (window.Q2Renderer) window.Q2Renderer.choose(to);
	});
});

/* The renderers the page can switch between (one per build) */
qboolean HL_IsBrowserRenderer(const char *name)
{
	return !strcmp(name, "gles3") || !strcmp(name, "soft");
}

/*
 * Called when the renderer is (re)started: if the other build's renderer is
 * asked for, starts the switch to that build and returns true; the caller goes
 * on with this build's renderer until the page reloads.
 */
qboolean HL_SwitchRenderer(const char *name)
{
	if (!HL_IsBrowserRenderer(name) || !strcmp(name, HL_RENDERER))
	{
		return false;
	}

	Com_Printf("Switching to the %s renderer: reloading the page...\n", name);
	CL_WriteConfiguration();
	hl_js_switch_renderer(name);
	return true;
}

/* This build's renderer */
const char *HL_BuildRenderer(void)
{
	return HL_RENDERER;
}
