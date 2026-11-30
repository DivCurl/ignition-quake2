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
 * Headless stand-in for the small part of SDL 3 that Yamagi Quake II's
 * software renderer (sw_main.c, sw_misc.c) and SDL sound backend
 * (sound/sdl.c) use. Implemented in engine/sdl_headless.c: the "texture"
 * is a 32-bit frame in linear memory that the host reads, and the audio
 * "device" is a callback the host pulls from. Nothing here talks to a
 * real display or sound card.
 */

#ifndef HEADLESS_SDL3_SDL_H
#define HEADLESS_SDL3_SDL_H

#include <stdint.h>
#include <stdbool.h>
#include <stdlib.h>
#include <string.h>

typedef uint8_t Uint8;
typedef int16_t Sint16;
typedef uint16_t Uint16;
typedef int32_t Sint32;
typedef uint32_t Uint32;
typedef int64_t Sint64;
typedef uint64_t Uint64;

#define SDL_LIL_ENDIAN 1234
#define SDL_BIG_ENDIAN 4321
#define SDL_BYTEORDER SDL_LIL_ENDIAN	/* WebAssembly is little-endian */

#define SDL_MAJOR_VERSION 3
#define SDL_MINOR_VERSION 2
#define SDL_MICRO_VERSION 0
#define SDL_VERSIONNUM(major, minor, patch) ((major) * 1000000 + (minor) * 1000 + (patch))
#define SDL_VERSIONNUM_MAJOR(version) ((version) / 1000000)
#define SDL_VERSIONNUM_MINOR(version) (((version) / 1000) % 1000)
#define SDL_VERSIONNUM_MICRO(version) ((version) % 1000)
#define SDL_VERSION SDL_VERSIONNUM(SDL_MAJOR_VERSION, SDL_MINOR_VERSION, SDL_MICRO_VERSION)
#define SDL_VERSION_ATLEAST(X, Y, Z) (SDL_VERSION >= SDL_VERSIONNUM(X, Y, Z))

#define SDL_stack_alloc(type, count) ((type *)malloc(sizeof(type) * (count)))
#define SDL_stack_free(data) free(data)

/* Init */
#define SDL_INIT_AUDIO 0x00000010u
#define SDL_INIT_VIDEO 0x00000020u
typedef Uint32 SDL_InitFlags;

bool SDL_Init(SDL_InitFlags flags);
SDL_InitFlags SDL_WasInit(SDL_InitFlags flags);
void SDL_QuitSubSystem(SDL_InitFlags flags);
const char *SDL_GetError(void);
int SDL_GetVersion(void);
Uint64 SDL_GetTicks(void);

/* Video: one window, one renderer, one streaming texture */
typedef struct SDL_Window SDL_Window;
typedef struct SDL_Renderer SDL_Renderer;
typedef struct SDL_Texture SDL_Texture;
typedef Uint64 SDL_WindowFlags;

typedef struct SDL_Rect
{
	int x, y;
	int w, h;
} SDL_Rect;

typedef struct SDL_FRect
{
	float x, y;
	float w, h;
} SDL_FRect;

#define SDL_WINDOW_HIGH_PIXEL_DENSITY 0x0000000000002000ull

typedef enum SDL_PixelFormat
{
	SDL_PIXELFORMAT_ARGB8888 = 0x16362004u,
	SDL_PIXELFORMAT_BGRA8888 = 0x16862004u
} SDL_PixelFormat;

typedef enum SDL_TextureAccess
{
	SDL_TEXTUREACCESS_STATIC,
	SDL_TEXTUREACCESS_STREAMING,
	SDL_TEXTUREACCESS_TARGET
} SDL_TextureAccess;

SDL_WindowFlags SDL_GetWindowFlags(SDL_Window *window);
bool SDL_SetWindowTitle(SDL_Window *window, const char *title);

SDL_Renderer *SDL_CreateRenderer(SDL_Window *window, const char *name);
void SDL_DestroyRenderer(SDL_Renderer *renderer);
bool SDL_SetRenderVSync(SDL_Renderer *renderer, int vsync);
bool SDL_SetRenderDrawColor(SDL_Renderer *renderer, Uint8 r, Uint8 g, Uint8 b, Uint8 a);
bool SDL_RenderClear(SDL_Renderer *renderer);
bool SDL_RenderTexture(SDL_Renderer *renderer, SDL_Texture *texture, const SDL_FRect *srcrect, const SDL_FRect *dstrect);
bool SDL_RenderPresent(SDL_Renderer *renderer);
bool SDL_GetCurrentRenderOutputSize(SDL_Renderer *renderer, int *w, int *h);

SDL_Texture *SDL_CreateTexture(SDL_Renderer *renderer, SDL_PixelFormat format, SDL_TextureAccess access, int w, int h);
void SDL_DestroyTexture(SDL_Texture *texture);
bool SDL_LockTexture(SDL_Texture *texture, const SDL_Rect *rect, void **pixels, int *pitch);
void SDL_UnlockTexture(SDL_Texture *texture);

/* Audio: a stream whose callback the host pulls from */
typedef Uint32 SDL_AudioDeviceID;
#define SDL_AUDIO_DEVICE_DEFAULT_PLAYBACK ((SDL_AudioDeviceID)0xFFFFFFFFu)

typedef enum SDL_AudioFormat
{
	SDL_AUDIO_U8 = 0x0008u,
	SDL_AUDIO_S16 = 0x8010u
} SDL_AudioFormat;

typedef struct SDL_AudioSpec
{
	SDL_AudioFormat format;
	int channels;
	int freq;
} SDL_AudioSpec;

typedef struct SDL_AudioStream SDL_AudioStream;
typedef void (*SDL_AudioStreamCallback)(void *userdata, SDL_AudioStream *stream,
	int additional_amount, int total_amount);

const char *SDL_GetCurrentAudioDriver(void);
SDL_AudioStream *SDL_OpenAudioDeviceStream(SDL_AudioDeviceID devid, const SDL_AudioSpec *spec,
	SDL_AudioStreamCallback callback, void *userdata);
bool SDL_PutAudioStreamData(SDL_AudioStream *stream, const void *buf, int len);
SDL_AudioDeviceID SDL_GetAudioStreamDevice(SDL_AudioStream *stream);
bool SDL_ResumeAudioDevice(SDL_AudioDeviceID devid);
bool SDL_PauseAudioDevice(SDL_AudioDeviceID devid);
void SDL_DestroyAudioStream(SDL_AudioStream *stream);

#endif
