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
 * hunk_headless.c -- the hunk allocator (in place of Yamagi's
 * backends/unix/shared/hunk.c). Yamagi reserves address space with mmap,
 * fills it, then trims it with mremap/munmap. WebAssembly can't reserve
 * address space, so a hunk is malloc'd at its maximum and shrunk with
 * realloc at Hunk_End. Shrinking keeps the block where it is (dlmalloc
 * splits it), which Hunk_End checks, because the renderer keeps pointers
 * into it. The browser client is built with it too (scripts/build-client.sh).
 */

#include "common/header/common.h"

static byte *membase;
static size_t maxhunksize;
static size_t curhunksize;

void *Hunk_Begin(int maxsize)
{
	/* plus room for the size header and cacheline rounding, as hunk.c */
	maxhunksize = maxsize + sizeof(size_t) + 32;
	curhunksize = 0;

	membase = malloc(maxhunksize);

	if (membase == NULL)
	{
		Sys_Error("unable to allocate %d bytes", maxsize);
	}

	*((size_t *)membase) = curhunksize;

	return membase + sizeof(size_t);
}

void *Hunk_Alloc(int size)
{
	byte *buf;

	/* round to cacheline */
	size = (size + 31) & ~31;

	if (curhunksize + size > maxhunksize)
	{
		Sys_Error("%s: overflow %d > %d", __func__, (int)(curhunksize + size), (int)maxhunksize);
	}

	buf = membase + sizeof(size_t) + curhunksize;
	curhunksize += size;
	return buf;
}

int Hunk_End(void)
{
	byte *n = realloc(membase, curhunksize + sizeof(size_t));

	if (n != membase)
	{
		Sys_Error("Hunk_End: hunk moved while shrinking");
	}

	*((size_t *)membase) = curhunksize + sizeof(size_t);

	return curhunksize;
}

void Hunk_Free(void *base)
{
	if (base)
	{
		free(((byte *)base) - sizeof(size_t));
	}
}
