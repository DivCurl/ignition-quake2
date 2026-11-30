/*
 * Copyright (C) 2026 Mike Dillmann (DivCurl)
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or (at
 * your option) any later version. (The engine's platform code is GPL v2
 * or later, as the Yamagi Quake II code it is built with: see CREDITS.md.)
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 * sdl_headless.c -- the headless SDL stand-in declared in shim/SDL3/SDL.h.
 *
 * Video: the software renderer converts its 8-bit frame through the
 * palette into a 32-bit "streaming texture" (ARGB8888, which is B, G, R, A
 * in memory) and "presents" it. Here the texture is a plain buffer in
 * linear memory; the host reads it after a frame (q2_framebuffer and
 * friends in sys_headless.c). SDL_RenderPresent counts presented frames.
 *
 * Audio: a silent device. It opens, so the engine's sound system starts
 * and loads the sounds a map registers (the game data analysis logs those
 * files), but nothing ever pulls its mix: sound is played by the browser
 * client, not here.
 */

#include <SDL3/SDL.h>
#include <time.h>

struct SDL_Window { int unused; };
struct SDL_Renderer { int unused; };
struct SDL_Texture { int w, h; Uint32 *pixels; };

static SDL_InitFlags hl_inited;
static const char *hl_error = "";

static struct SDL_Renderer hl_renderer;
static struct SDL_Texture hl_texture;

/* Read by sys_headless.c */
Uint32 *hl_frame_pixels;
int hl_frame_width, hl_frame_height;
int hl_frames_presented;

bool SDL_Init(SDL_InitFlags flags)
{
	hl_inited |= flags;
	return true;
}

SDL_InitFlags SDL_WasInit(SDL_InitFlags flags)
{
	return hl_inited & flags;
}

void SDL_QuitSubSystem(SDL_InitFlags flags)
{
	hl_inited &= ~flags;
}

const char *SDL_GetError(void)
{
	return hl_error;
}

int SDL_GetVersion(void)
{
	return SDL_VERSION;
}

Uint64 SDL_GetTicks(void)
{
	struct timespec ts;

	clock_gettime(CLOCK_MONOTONIC, &ts);
	return (Uint64)ts.tv_sec * 1000 + ts.tv_nsec / 1000000;
}

SDL_WindowFlags SDL_GetWindowFlags(SDL_Window *window)
{
	return 0;	/* not high-DPI aware: the drawable is exactly the requested size */
}

bool SDL_SetWindowTitle(SDL_Window *window, const char *title)
{
	return true;
}

SDL_Renderer *SDL_CreateRenderer(SDL_Window *window, const char *name)
{
	return &hl_renderer;
}

void SDL_DestroyRenderer(SDL_Renderer *renderer)
{
}

bool SDL_SetRenderVSync(SDL_Renderer *renderer, int vsync)
{
	return true;
}

bool SDL_SetRenderDrawColor(SDL_Renderer *renderer, Uint8 r, Uint8 g, Uint8 b, Uint8 a)
{
	return true;
}

bool SDL_RenderClear(SDL_Renderer *renderer)
{
	if (hl_texture.pixels)
	{
		memset(hl_texture.pixels, 0, (size_t)hl_texture.w * hl_texture.h * 4);
	}
	return true;
}

bool SDL_RenderTexture(SDL_Renderer *renderer, SDL_Texture *texture,
	const SDL_FRect *srcrect, const SDL_FRect *dstrect)
{
	return true;
}

bool SDL_RenderPresent(SDL_Renderer *renderer)
{
	hl_frames_presented++;
	return true;
}

bool SDL_GetCurrentRenderOutputSize(SDL_Renderer *renderer, int *w, int *h)
{
	*w = hl_texture.w;
	*h = hl_texture.h;
	return true;
}

SDL_Texture *SDL_CreateTexture(SDL_Renderer *renderer, SDL_PixelFormat format,
	SDL_TextureAccess access, int w, int h)
{
	free(hl_texture.pixels);
	hl_texture.w = w;
	hl_texture.h = h;
	hl_texture.pixels = calloc((size_t)w * h, 4);
	if (!hl_texture.pixels)
	{
		hl_error = "headless: out of memory for the frame";
		return NULL;
	}
	hl_frame_pixels = hl_texture.pixels;
	hl_frame_width = w;
	hl_frame_height = h;
	return &hl_texture;
}

void SDL_DestroyTexture(SDL_Texture *texture)
{
	free(texture->pixels);
	texture->pixels = NULL;
	hl_frame_pixels = NULL;
	hl_frame_width = hl_frame_height = 0;
}

bool SDL_LockTexture(SDL_Texture *texture, const SDL_Rect *rect, void **pixels, int *pitch)
{
	*pitch = texture->w * 4;
	*pixels = texture->pixels + (rect ? rect->y * texture->w + rect->x : 0);
	return true;
}

void SDL_UnlockTexture(SDL_Texture *texture)
{
}

const char *SDL_GetCurrentAudioDriver(void)
{
	return "headless (silent)";
}

struct SDL_AudioStream { int unused; };
static struct SDL_AudioStream hl_audio_stream;

SDL_AudioStream *SDL_OpenAudioDeviceStream(SDL_AudioDeviceID devid, const SDL_AudioSpec *spec,
	SDL_AudioStreamCallback callback, void *userdata)
{
	return &hl_audio_stream;	/* silent: the callback is never called */
}

bool SDL_PutAudioStreamData(SDL_AudioStream *stream, const void *buf, int len)
{
	return true;
}

SDL_AudioDeviceID SDL_GetAudioStreamDevice(SDL_AudioStream *stream)
{
	return 1;
}

bool SDL_ResumeAudioDevice(SDL_AudioDeviceID devid)
{
	return true;
}

bool SDL_PauseAudioDevice(SDL_AudioDeviceID devid)
{
	return true;
}

void SDL_DestroyAudioStream(SDL_AudioStream *stream)
{
}
