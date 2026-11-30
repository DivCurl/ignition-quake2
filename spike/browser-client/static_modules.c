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
 * static_modules.c -- spike: the renderer (ref_gles3) and the game
 * (baseq2) are linked into the client instead of loaded as Emscripten
 * side modules. Qwasm2's loader asks dlopen/dlsym for them by name;
 * build-client.sh links with --wrap so those calls land here.
 */

#include <string.h>
#include "client/vid/header/ref.h"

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

	if (!strcmp(b, "ref_gles3.wasm"))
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
	if (!strcmp(base_name(path), "ref_gles3.wasm"))
	{
		return true;
	}

	return __real_Sys_IsFile(path);
}
