/*
 * Copyright (C) 1997-2001 Id Software, Inc.
 * Copyright (C) 2010 Yamagi Burmeister
 * Copyright (C) 2026 Mike Dillmann (DivCurl)
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or (at
 * your option) any later version.
 *
 * sys_headless.c -- system driver for running Yamagi Quake II as a WASI
 * reactor module (in place of backends/unix/main.c, system.c and
 * generic/misc.c), plus the q2_* host interface. The host (Java/Chicory)
 * drives the engine through the q2_* exports.
 *
 * The renderer (ref_soft) and the game (baseq2) are linked into the same
 * module, so "loading" them returns their entry points directly.
 *
 * Guest file system (WASI mounts made by the host):
 *   /quake2  the game data folder, holding baseq2/ (read only)
 *   /user    this player's writable folder (Yamagi's home dir: config,
 *            saves, screenshots), searched first; optional
 *
 * Host imports besides WASI: q2_net (net_headless.c) and q2_fs.list, a
 * directory listing for hosts where WASI's fails (HL_OpenDir below).
 */

#include "common/header/common.h"
#include "common/header/glob.h"
#include "client/header/client.h"
#include "client/vid/header/ref.h"
#include <errno.h>
#include <time.h>
#include <dirent.h>
#include <sys/stat.h>
#include <unistd.h>
#include <fcntl.h>
#include <wasi/api.h>

#define Q2_EXPORT(name) __attribute__((export_name(name)))

#define GUEST_DATADIR "/quake2"
#define GUEST_USERDIR "/user"

/* Statically linked modules (renamed glue in build-engine.sh keeps their
   own Com_Printf/Sys_Error apart from the engine's) */
refexport_t GetRefAPI(refimport_t imp);
void *GetGameAPI(void *import);
extern const char hl_game[];	/* the game linked in: "baseq2", "xatrix" ... (build-engine.sh) */

static qboolean hl_has_userdir;

void HL_ServerInit(void);	/* sv_headless.c */

/*
===============================================================================

FILES

===============================================================================
*/

/* The renderer "library" vid.c looks for next to the binary (see Sys_GetBinaryDir) */
#define HL_REFSOFT_PATH GUEST_DATADIR "/ref_soft.so"

/*
 * Every stat in the engine comes here (linked with --wrap=stat, see
 * build-engine.sh); Yamagi's Q_fopen, for one, stats a file before opening
 * it. Chicory's WASI stat, fstat and fd_readdir read "unix:*" attributes,
 * which Windows hosts don't have, and fail with ENOTSUP (Linux hosts are
 * fine). There, opening with O_DIRECTORY still tells a directory (opens)
 * from a file (ENOTDIR), and seeking to the end gives a file's size.
 */
int __real_stat(const char *restrict path, struct stat *restrict sb);

int __wrap_stat(const char *restrict path, struct stat *restrict sb)
{
	int fd;
	off_t size;

	if (__real_stat(path, sb) == 0)
	{
		return 0;
	}

	if (errno != ENOTSUP)
	{
		return -1;
	}

	memset(sb, 0, sizeof(*sb));

	if ((fd = open(path, O_RDONLY | O_DIRECTORY)) >= 0)
	{
		close(fd);
		sb->st_mode = S_IFDIR | 0755;
		return 0;
	}

	if (errno != ENOTDIR || (fd = open(path, O_RDONLY)) < 0)
	{
		return -1;
	}

	size = lseek(fd, 0, SEEK_END);
	close(fd);
	sb->st_mode = S_IFREG | 0644;
	sb->st_size = size < 0 ? 0 : size;
	return 0;
}

/*
 * Directory listing. Chicory's WASI fd_readdir fails with ENOTSUP on
 * Windows hosts, as stat does; there, the host lists the directory instead
 * (q2_fs.list in Quake2Engine.java: the names, each ending in a NUL, and
 * the size they need, or -1 if it isn't a directory).
 */
__attribute__((import_module("q2_fs"), import_name("list")))
extern int hl_fs_list(const char *path, int pathlen, char *buf, int buflen);

typedef struct
{
	DIR *dir;			/* WASI's listing, or NULL for the host's */
	char path[MAX_OSPATH];
	char *names, *next, *end;
} hl_dir_t;

/* Switches d to the host's listing; false if it has none */
static qboolean HL_HostList(hl_dir_t *d)
{
	int size = 4096, need;

	for (;;)
	{
		if ((d->names = malloc(size)) == NULL)
		{
			return false;
		}

		need = hl_fs_list(d->path, strlen(d->path), d->names, size);

		if (need < 0)
		{
			free(d->names);
			d->names = NULL;
			return false;
		}

		if (need <= size)
		{
			d->next = d->names;
			d->end = d->names + need;
			return true;
		}

		free(d->names);
		size = need;
	}
}

static hl_dir_t *HL_OpenDir(const char *path)
{
	hl_dir_t *d;

	if ((d = calloc(1, sizeof(*d))) == NULL)
	{
		return NULL;
	}

	Q_strlcpy(d->path, path, sizeof(d->path));

	if ((d->dir = opendir(path)) == NULL && (errno != ENOTSUP || !HL_HostList(d)))
	{
		free(d);
		return NULL;
	}

	return d;
}

/* The next name, without "." and ".."; NULL at the end */
static const char *HL_ReadDir(hl_dir_t *d)
{
	struct dirent *e;
	const char *name;

	while (d->dir)
	{
		errno = 0;

		if ((e = readdir(d->dir)) == NULL)
		{
			if (errno != ENOTSUP)
			{
				return NULL;
			}

			closedir(d->dir);
			d->dir = NULL;

			if (!HL_HostList(d))
			{
				return NULL;
			}

			break;
		}

		if (strcmp(e->d_name, ".") && strcmp(e->d_name, ".."))
		{
			return e->d_name;
		}
	}

	while (d->next && d->next < d->end)
	{
		name = d->next;
		d->next += strlen(name) + 1;

		if (strcmp(name, ".") && strcmp(name, ".."))
		{
			return name;
		}
	}

	return NULL;
}

static void HL_CloseDir(hl_dir_t *d)
{
	if (d->dir)
	{
		closedir(d->dir);
	}

	free(d->names);
	free(d);
}

qboolean Sys_IsDir(const char *path)
{
	struct stat sb;

	return (stat(path, &sb) == 0 && S_ISDIR(sb.st_mode)) ? true : false;
}

qboolean Sys_IsFile(const char *path)
{
	struct stat sb;

	if (!strcmp(path, HL_REFSOFT_PATH))
	{
		return true;	/* linked in */
	}

	return (stat(path, &sb) == 0 && S_ISREG(sb.st_mode)) ? true : false;
}

void Sys_Mkdir(const char *path)
{
	if (!Sys_IsDir(path) && mkdir(path, 0755) != 0 && errno != EEXIST)
	{
		Com_Printf("Couldn't create dir %s: %s\n", path, strerror(errno));
	}
}

void Sys_Remove(const char *path)
{
	if (remove(path) == -1 && errno != ENOENT)
	{
		Com_Printf("%s: remove %s: %s\n", __func__, path, strerror(errno));
	}
}

int Sys_Rename(const char *from, const char *to)
{
	return rename(from, to);
}

void Sys_RemoveDir(const char *path)
{
	char filepath[MAX_OSPATH];
	const char *name;
	hl_dir_t *directory;

	if (Sys_IsDir(path) && (directory = HL_OpenDir(path)) != NULL)
	{
		while ((name = HL_ReadDir(directory)) != NULL)
		{
			snprintf(filepath, MAX_OSPATH, "%s/%s", path, name);
			Sys_Remove(filepath);
		}

		HL_CloseDir(directory);
		rmdir(path);
	}
}

/* The guest has no symlinks or relative mounts: "real" is the path itself,
   if it exists, without a trailing slash. */
qboolean Sys_Realpath(const char *in, char *out, size_t size)
{
	size_t n;

	if (!Sys_IsDir(in) && !Sys_IsFile(in))
	{
		return false;
	}

	Q_strlcpy(out, in, size);
	n = strlen(out);

	while (n > 1 && out[n - 1] == '/')
	{
		out[--n] = '\0';
	}

	return true;
}

/*
 * The working directory, kept here rather than in WASI: the server changes to
 * save/current to write and read a level's state (sv_save.c), and the game
 * opens its .sav files there by bare name. __wrap_fopen resolves relative
 * names against it. "" is the data folder.
 */
static char hl_workdir[MAX_OSPATH];

void Sys_GetWorkDir(char *buffer, size_t len)
{
	Q_strlcpy(buffer, hl_workdir[0] ? hl_workdir : GUEST_DATADIR, len);
}

qboolean Sys_SetWorkDir(char *path)
{
	if (!Sys_IsDir(path))
	{
		return false;
	}

	if (!strcmp(path, GUEST_DATADIR))
	{
		hl_workdir[0] = '\0';
	}
	else
	{
		Q_strlcpy(hl_workdir, path, sizeof(hl_workdir));
	}

	return true;
}

/* Renderers are looked for next to the binary: report the data folder, so
   vid.c's "ref_soft.so" check lands on a name Sys_IsFile answers for. */
const char *Sys_GetBinaryDir(void)
{
	return GUEST_DATADIR "/";
}

char *Sys_GetHomeDir(void)
{
	return hl_has_userdir ? GUEST_USERDIR "/" : NULL;
}

/* Finds path with each component matched in any case (as on Windows), so
   an install with BASEQ2/PAK0.PAK works on a case-sensitive host. The
   first component is the WASI mount point and must match exactly. */
static qboolean HL_FindAnyCase(const char *path, char *out, int size)
{
	char comp[MAX_OSPATH];
	const char *p = path;
	int n, len = 0;
	hl_dir_t *dir;
	const char *e;
	qboolean first = true, found;

	out[0] = 0;

	while (*p)
	{
		while (*p == '/')
		{
			p++;
		}

		if (!*p)
		{
			break;
		}

		for (n = 0; p[n] && p[n] != '/' && n < MAX_OSPATH - 1; n++)
		{
			comp[n] = p[n];
		}

		comp[n] = 0;
		p += n;

		found = false;

		if (first)
		{
			found = true;	/* the mount point */
		}
		else if ((dir = HL_OpenDir(out)) != NULL)
		{
			while ((e = HL_ReadDir(dir)) != NULL)
			{
				if (!Q_strcasecmp(e, comp))
				{
					Q_strlcpy(comp, e, sizeof(comp));
					found = true;
					break;
				}
			}

			HL_CloseDir(dir);
		}

		if (!found || len + 1 + (int)strlen(comp) >= size)
		{
			return false;
		}

		out[len++] = '/';
		Q_strlcpy(out + len, comp, size - len);
		len += strlen(comp);
		first = false;
	}

	return len > 0;
}

/* Every fopen in the engine comes here (linked with --wrap=fopen, see
   build-engine.sh). A relative name is in the working directory
   (Sys_SetWorkDir). A read that fails is retried with the name matched in
   any case. */
FILE *__real_fopen(const char *path, const char *mode);

FILE *__wrap_fopen(const char *path, const char *mode)
{
	char fixed[MAX_OSPATH], full[MAX_OSPATH];
	FILE *f;

	if (path[0] != '/' && hl_workdir[0])
	{
		Com_sprintf(full, sizeof(full), "%s/%s", hl_workdir, path);
		path = full;
	}

	f = __real_fopen(path, mode);

	if (!f && mode[0] == 'r' && path[0] == '/' && HL_FindAnyCase(path, fixed, sizeof(fixed)))
	{
		f = __real_fopen(fixed, mode);
	}

	return f;
}

/* Directory listing (savegames, maps, mods) */
static char findbase[MAX_OSPATH];
static char findpath[MAX_OSPATH];
static char findpattern[MAX_OSPATH];
static hl_dir_t *fdir;

static char *Sys_FindMatch(void)
{
	const char *d;

	while ((d = HL_ReadDir(fdir)) != NULL)
	{
		if (!*findpattern || glob_match(findpattern, (char *)d))
		{
			Com_sprintf(findpath, sizeof(findpath), "%s/%s", findbase, d);
			return findpath;
		}
	}

	return NULL;
}

char *Sys_FindFirst(const char *path, unsigned musthave, unsigned canhave)
{
	char *p;

	if (fdir)
	{
		Sys_Error("Sys_BeginFind without close");
	}

	Q_strlcpy(findbase, path, sizeof(findbase));

	if ((p = strrchr(findbase, '/')) != NULL)
	{
		*p = 0;
		Q_strlcpy(findpattern, p + 1, sizeof(findpattern));
	}
	else
	{
		strcpy(findpattern, "*");
	}

	if (strcmp(findpattern, "*.*") == 0)
	{
		strcpy(findpattern, "*");
	}

	if ((fdir = HL_OpenDir(findbase)) == NULL)
	{
		return NULL;
	}

	return Sys_FindMatch();
}

char *Sys_FindNext(unsigned musthave, unsigned canhave)
{
	return fdir ? Sys_FindMatch() : NULL;
}

void Sys_FindClose(void)
{
	if (fdir != NULL)
	{
		HL_CloseDir(fdir);
	}

	fdir = NULL;
}

/*
===============================================================================

MODULES (statically linked)

===============================================================================
*/

void *Sys_GetGameAPI(void *parms)
{
	Com_Printf("Game: %s, linked in\n", hl_game);
	return GetGameAPI(parms);
}

void Sys_UnloadGame(void)
{
}

void *Sys_LoadLibrary(const char *path, const char *sym, void **handle)
{
	const char *base = strrchr(path, '/');

	base = base ? base + 1 : path;
	*handle = NULL;

	if (sym && !strcmp(sym, "GetRefAPI") && !strncmp(base, "ref_soft.", 9))
	{
		*handle = (void *)1;
		return (void *)GetRefAPI;
	}

	Com_DPrintf("%s: no library %s in this build\n", __func__, path);
	return NULL;
}

void *Sys_GetProcAddress(void *handle, const char *sym)
{
	return NULL;
}

void Sys_FreeLibrary(void *handle)
{
}

/*
===============================================================================

SYSTEM

===============================================================================
*/

void Sys_Init(void)
{
}

void Sys_SetupFPU(void)
{
}

char *Sys_ConsoleInput(void)
{
	return NULL;
}

void Sys_ConsoleOutput(char *string)
{
	/* drop the color markers (\1 red, \2 green) used for terminals */
	if (string[0] == 0x01 || string[0] == 0x02)
	{
		string++;
	}

	fputs(string, stdout);
}

void Sys_Error(const char *error, ...)
{
	va_list argptr;
	char string[1024];

	va_start(argptr, error);
	vsnprintf(string, sizeof(string), error, argptr);
	va_end(argptr);

	fprintf(stderr, "Error: %s\n", string);
	fflush(stdout);
	fflush(stderr);

	exit(1);	/* WASI proc_exit: the host sees an exit exception, not a JVM exit */
}

void Sys_Quit(void)
{
	CL_Shutdown();	/* writes config.cfg to the home dir */
	Qcommon_Shutdown();
	fflush(stdout);
	exit(0);
}

long long Sys_Microseconds(void)
{
	static long long first;
	struct timespec now;
	long long t;

	clock_gettime(CLOCK_MONOTONIC, &now);
	t = (long long)now.tv_sec * 1000000ll + now.tv_nsec / 1000;

	if (!first)
	{
		first = t - 1000;	/* never return 0, as system.c */
	}

	return t - first;
}

int Sys_Milliseconds(void)
{
	return (int)(Sys_Microseconds() / 1000ll);
}

void Sys_Nanosleep(int nanosec)
{
	/* never sleep: the host paces frames */
}

/*
===============================================================================

HOST INTERFACE (exports)

===============================================================================
*/

void VID_HeadlessSetSize(int width, int height);
void IN_HeadlessMouse(int dx, int dy);
void Qcommon_HeadlessFrame(int usec);

extern unsigned int *hl_frame_pixels;
extern int hl_frame_width, hl_frame_height;
extern int hl_frames_presented;

static long long hl_oldtime;
static int hl_initialized;

#define MAX_ARGS 64
static char *argv_ptrs[MAX_ARGS + 1];
static char *argv_buf;

/* Read the WASI command-line arguments (a reactor has no main to receive them). */
static int read_args(void)
{
	__wasi_size_t argc, bufsize;
	char **tmp;

	if (__wasi_args_sizes_get(&argc, &bufsize) != 0 || argc == 0)
	{
		argv_ptrs[0] = "quake2";
		return 1;
	}

	if (argc > MAX_ARGS)
	{
		argc = MAX_ARGS;
	}

	tmp = malloc((argc + 1) * sizeof(char *));
	argv_buf = malloc(bufsize);
	__wasi_args_get((uint8_t **)tmp, (uint8_t *)argv_buf);
	memcpy(argv_ptrs, tmp, argc * sizeof(char *));
	free(tmp);
	return (int)argc;
}

/*
 * Initialize the engine at the given frame size. Engine options (+map,
 * +set ...) come from the WASI arguments; the data dir is always
 * /quake2, and /user is the home dir when the host mounted it.
 */
Q2_EXPORT("q2_init")
int q2_init(int width, int height)
{
	int argc;

	if (hl_initialized)
	{
		return -1;
	}

	argc = read_args();

	Q_strlcpy(datadir, GUEST_DATADIR, sizeof(datadir));
	hl_has_userdir = Sys_IsDir(GUEST_USERDIR);

	VID_HeadlessSetSize(width, height);

	Qcommon_Init(argc, argv_ptrs);	/* returns in a headless build (patch 01) */
	HL_ServerInit();

	hl_oldtime = Sys_Microseconds();
	hl_initialized = 1;
	return 0;
}

/*
 * Run the engine for the real time elapsed since the last call (as the
 * main loop in frame.c does, without its sleep). Returns the number of
 * frames presented so far; it only advances when a frame was rendered
 * (the engine caps rendering at vid_maxfps outside a timedemo).
 */
Q2_EXPORT("q2_frame")
int q2_frame(void)
{
	long long newtime = Sys_Microseconds();

	curtime = (int)(newtime / 1000ll);
	Qcommon_HeadlessFrame((int)(newtime - hl_oldtime));
	hl_oldtime = newtime;
	return hl_frames_presented;
}

/* The frame: 32-bit pixels, B G R A in memory (SDL's ARGB8888), no padding */
Q2_EXPORT("q2_framebuffer") unsigned int *q2_framebuffer(void) { return hl_frame_pixels; }
Q2_EXPORT("q2_width") int q2_width(void) { return hl_frame_width; }
Q2_EXPORT("q2_height") int q2_height(void) { return hl_frame_height; }

/* The browser client's loads so far, times 2, plus 1 when the last was the autosave */
int HL_ServerLoads(void);	/* sv_headless.c */
Q2_EXPORT("q2_sv_loads") int q2_sv_loads(void) { return HL_ServerLoads(); }

/* The server's current map ("base1"), or "" when no server runs */
const char *HL_ServerMap(void);	/* sv_headless.c */
Q2_EXPORT("q2_sv_map") const char *q2_sv_map(void) { return HL_ServerMap(); }

/* The server's first player slot: -1 no server, 0 free, 1 zombie, 2 connected, 3 spawned */
int HL_ServerClientState(void);	/* sv_headless.c */
Q2_EXPORT("q2_sv_client_state") int q2_sv_client_state(void) { return HL_ServerClientState(); }

/*
 * The game's state as text for the gateway (g_headless.c, one per game): the
 * level, the players, the monsters near them and the deaths since the last
 * call, which it takes. "" while no level runs.
 */
int HL_ServerInGame(void);	/* sv_headless.c */
int HL_GameReport(char *buf, int size);	/* g_headless.c */
static char hl_report[16384];
Q2_EXPORT("q2_sv_report")
const char *q2_sv_report(void)
{
	hl_report[0] = 0;
	if (HL_ServerInGame())
	{
		HL_GameReport(hl_report, sizeof(hl_report));
	}
	return hl_report;
}

/* Client state: 0 uninitialized, 1 disconnected, 2 connecting, 3 connected, 4 active */
Q2_EXPORT("q2_cl_state") int q2_cl_state(void) { return cls.state; }

/* Frames counted by a running timedemo (cl_timedemo), 0 otherwise */
Q2_EXPORT("q2_timedemo_frames")
int q2_timedemo_frames(void)
{
	return (cl_timedemo && cl_timedemo->value) ? cl.timedemo_frames : 0;
}

/* Key event with a Quake II key code (keyboard.h: ASCII for printable keys, K_* for the rest) */
Q2_EXPORT("q2_key")
void q2_key(int key, int down)
{
	Key_Event(key, down ? true : false, (key < 32 || key > 126) ? true : false);
}

/* A typed character, for the console and text fields */
Q2_EXPORT("q2_char")
void q2_char(int c)
{
	Char_Event(c);
}

/* Mouse movement in pixels, added up until the next frame */
Q2_EXPORT("q2_mouse")
void q2_mouse(int dx, int dy)
{
	IN_HeadlessMouse(dx, dy);
}

/* Append console text (must end with a newline to execute) */
Q2_EXPORT("q2_cmd")
void q2_cmd(char *text)
{
	Cbuf_AddText(text);
}

/* The host ends a game that is still running: shut down as quit does,
   which writes config.cfg, without exiting. */
Q2_EXPORT("q2_shutdown")
void q2_shutdown(void)
{
	if (hl_initialized)
	{
		hl_initialized = 0;
		CL_Shutdown();
		Qcommon_Shutdown();
	}
}

Q2_EXPORT("q2_alloc") void *q2_alloc(int size) { return malloc(size); }
Q2_EXPORT("q2_free") void q2_free(void *p) { free(p); }
