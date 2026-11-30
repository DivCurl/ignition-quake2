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
 * in_headless.c -- input backend (in place of Yamagi's input/sdl3.c).
 * The host sends Quake II key codes and mouse movement (q2_key, q2_char,
 * q2_mouse in sys_headless.c); mouse movement is added up and applied
 * here as sdl3.c's IN_Move does: sensitivity, m_yaw, m_pitch, freelook,
 * +mlook, lookstrafe, m_filter. No gamepad or gyro.
 */

#include "client/header/client.h"
#include "client/input/header/input.h"

int sys_frame_time;

/* Read by the menus (gamepad and gyro pages, which stay hidden) */
qboolean joy_altselector_pressed = false;
gamepad_labels_t joy_current_lbls = LBL_SDL;
qboolean japanese_confirm = false;
qboolean show_gamepad = false, show_haptic = false, show_gyro = false;

cvar_t *freelook;
cvar_t *lookstrafe;
cvar_t *m_forward;
cvar_t *m_pitch;
cvar_t *m_side;
cvar_t *m_up;
cvar_t *m_yaw;
cvar_t *joy_layout;
cvar_t *gyro_mode;
cvar_t *sensitivity;

static cvar_t *exponential_speedup;
static cvar_t *m_filter;

#define MOUSE_MAX 3000
#define MOUSE_MIN 40

static float mouse_x, mouse_y;
static qboolean mlooking;

/* Called from the host between frames (the engine is driven from one thread) */
void IN_HeadlessMouse(int dx, int dy)
{
	mouse_x += dx;
	mouse_y += dy;
}

static void IN_MLookDown(void)
{
	mlooking = true;
}

static void IN_MLookUp(void)
{
	mlooking = false;
	IN_CenterView();
}

void IN_Init(void)
{
	Com_Printf("------- input initialization -------\n");

	mouse_x = mouse_y = 0;

	exponential_speedup = Cvar_Get("exponential_speedup", "0", CVAR_ARCHIVE);
	freelook = Cvar_Get("freelook", "1", CVAR_ARCHIVE);
	lookstrafe = Cvar_Get("lookstrafe", "0", CVAR_ARCHIVE);
	m_filter = Cvar_Get("m_filter", "0", CVAR_ARCHIVE);
	m_up = Cvar_Get("m_up", "1", CVAR_ARCHIVE);
	m_forward = Cvar_Get("m_forward", "1", CVAR_ARCHIVE);
	m_pitch = Cvar_Get("m_pitch", "0.022", CVAR_ARCHIVE);
	m_side = Cvar_Get("m_side", "0.8", CVAR_ARCHIVE);
	m_yaw = Cvar_Get("m_yaw", "0.022", CVAR_ARCHIVE);
	sensitivity = Cvar_Get("sensitivity", "3", CVAR_ARCHIVE);
	joy_layout = Cvar_Get("joy_layout", "0", CVAR_ARCHIVE);
	gyro_mode = Cvar_Get("gyro_mode", "2", CVAR_ARCHIVE);

	Cmd_AddCommand("+mlook", IN_MLookDown);
	Cmd_AddCommand("-mlook", IN_MLookUp);

	Com_Printf("Headless input: keys and mouse from the host\n");
	Com_Printf("------------------------------------\n\n");
}

void IN_Shutdown(void)
{
	Cmd_RemoveCommand("+mlook");
	Cmd_RemoveCommand("-mlook");
	Com_Printf("Shutting down input.\n");
}

void IN_Update(void)
{
	/* Key events arrive directly (Key_Event) between frames; nothing to poll */
	sys_frame_time = Sys_Milliseconds();
}

void IN_Move(usercmd_t *cmd)
{
	static float old_mouse_x;
	static float old_mouse_y;

	if (m_filter->value)
	{
		if ((mouse_x > 1) || (mouse_x < -1))
		{
			mouse_x = (mouse_x + old_mouse_x) * 0.5;
		}

		if ((mouse_y > 1) || (mouse_y < -1))
		{
			mouse_y = (mouse_y + old_mouse_y) * 0.5;
		}
	}

	old_mouse_x = mouse_x;
	old_mouse_y = mouse_y;

	if (mouse_x || mouse_y)
	{
		if (!exponential_speedup->value)
		{
			mouse_x *= sensitivity->value;
			mouse_y *= sensitivity->value;
		}
		else if ((mouse_x > MOUSE_MIN) || (mouse_y > MOUSE_MIN) ||
			(mouse_x < -MOUSE_MIN) || (mouse_y < -MOUSE_MIN))
		{
			mouse_x = (mouse_x * mouse_x * mouse_x) / 4;
			mouse_y = (mouse_y * mouse_y * mouse_y) / 4;
			mouse_x = mouse_x > MOUSE_MAX ? MOUSE_MAX : (mouse_x < -MOUSE_MAX ? -MOUSE_MAX : mouse_x);
			mouse_y = mouse_y > MOUSE_MAX ? MOUSE_MAX : (mouse_y < -MOUSE_MAX ? -MOUSE_MAX : mouse_y);
		}

		if ((in_strafe.state & 1) || (lookstrafe->value && mlooking))
		{
			cmd->sidemove += m_side->value * mouse_x;
		}
		else
		{
			cl.viewangles[YAW] -= m_yaw->value * mouse_x;
		}

		if ((mlooking || freelook->value) && !(in_strafe.state & 1))
		{
			cl.viewangles[PITCH] += m_pitch->value * mouse_y;
		}
		else
		{
			cmd->forwardmove -= m_forward->value * mouse_y;
		}

		mouse_x = mouse_y = 0;
	}
}

void In_FlushQueue(void)
{
	mouse_x = mouse_y = 0;
	Key_MarkAllUp();
}

qboolean IN_NumpadIsOn(void)
{
	return false;
}

void IN_GetClipboardText(char *out, size_t n)
{
	if (n > 0)
	{
		*out = '\0';
	}
}

int IN_SetClipboardText(const char *s)
{
	return 1;
}

/* Gamepad, gyro and haptics: called by the menus and the sound system; no device here */
void IN_ApplyJoyPreset(void)
{
}

qboolean IN_MatchJoyPreset(void)
{
	return false;
}

void StartCalibration(void)
{
}

qboolean IsCalibrationZero(void)
{
	return true;
}

void Haptic_Feedback(const char *name, int effect_volume, int effect_duration,
	int effect_delay, int effect_attack, int effect_fade,
	int effect_x, int effect_y, int effect_z, float effect_distance)
{
}

void Controller_Rumble(const char *name, vec3_t source, qboolean from_player,
	unsigned int duration, unsigned short int volume)
{
}
