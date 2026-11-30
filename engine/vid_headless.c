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
 * vid_headless.c -- the GLimp_* platform backend (in place of Yamagi's
 * glimp_sdl3.c) for a renderer with no display. The "window" is a token
 * handed to the renderer; its size is the one the host asked for
 * (q2_init), and the desktop mode reports the same size, so r_mode -1/-2
 * and the renderer's own fallbacks all land on it.
 */

#include "client/header/client.h"
#include "client/vid/header/ref.h"
#include <SDL3/SDL.h>

float glimp_refreshRate = -1.0f;

static int hl_width = 640, hl_height = 480;
static int hl_window_token;
static qboolean hl_window_up;

void VID_HeadlessSetSize(int width, int height)
{
	if (width < 320) width = 320;
	if (height < 240) height = 240;
	if (width > 2040) width = 2040;		/* R_ScanEdges' 12.20 fixed point overflows at 2048 */
	if (height > 1536) height = 1536;
	hl_width = width & ~7;
	hl_height = height;
}

qboolean GLimp_Init(void)
{
	Com_Printf("-------- vid initialization --------\n");
	Com_Printf("Headless video: %ix%i, frames read by the host\n", hl_width, hl_height);
	Com_Printf("------------------------------------\n\n");
	return true;
}

void GLimp_Shutdown(void)
{
	GLimp_ShutdownGraphics();
}

qboolean GLimp_InitGraphics(int fullscreen, int *pwidth, int *pheight)
{
	if (hl_window_up)
	{
		re.ShutdownContext();
		hl_window_up = false;
	}

	/* Always the host's size, whatever mode the renderer asked for */
	*pwidth = hl_width;
	*pheight = hl_height;

	if (re.PrepareForWindow() < 0)
	{
		return false;
	}

	/* The context needs viddef before it allocates its buffers */
	viddef.width = hl_width;
	viddef.height = hl_height;

	if (!re.InitContext(&hl_window_token))
	{
		return false;
	}
	hl_window_up = true;

	Com_Printf("Drawable size: %ix%i\n", viddef.width, viddef.height);
	return true;
}

void GLimp_ShutdownGraphics(void)
{
	hl_window_up = false;
}

void GLimp_GrabInput(qboolean grab)
{
}

float GLimp_GetRefreshRate(void)
{
	return 60.0f;
}

qboolean GLimp_GetDesktopMode(int *pwidth, int *pheight)
{
	*pwidth = hl_width;
	*pheight = hl_height;
	return true;
}

static const char *hl_display_indices[] = { "0", NULL };

const char **GLimp_GetDisplayIndices(void)
{
	return hl_display_indices;
}

int GLimp_GetNumVideoDisplays(void)
{
	return 1;
}

int GLimp_GetWindowDisplayIndex(void)
{
	return 0;
}

int GLimp_GetFrameworkVersion(void)
{
	return SDL_VERSIONNUM_MAJOR(SDL_GetVersion());	/* must match the renderer's GetRefAPI */
}
