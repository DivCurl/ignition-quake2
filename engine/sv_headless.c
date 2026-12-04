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
 * sv_headless.c -- the server's state for the host interface
 * (sys_headless.c), and the browser client's save and load (patch 04). Separate because the server's and the client's headers
 * can't be included together.
 */

#include "server/header/server.h"

/* The server's current map ("base1"), or "" when no server runs */
const char *HL_ServerMap(void)
{
	return sv.state ? sv.name : "";
}

/*
 * The state of the server's first player slot: 0 free, 1 zombie, 2 connected
 * (loading), 3 spawned (in the game); -1 when no server runs. A single-player
 * server has one slot: the gateway pauses the game while its player isn't in
 * it (GameServer).
 */
int HL_ServerClientState(void)
{
	if (!sv.state || !svs.clients)
	{
		return -1;
	}

	return svs.clients[0].state;
}

/* A level is running and its game is loaded: the game's report may be taken (g_headless.c) */
int HL_ServerInGame(void)
{
	return sv.state == ss_game && ge && svs.clients;
}

/* A player slot's state, as HL_ServerClientState's (3: in the game); -1 out of range */
int HL_SlotState(int slot)
{
	if (!sv.state || !svs.clients || slot < 0 || slot >= maxclients->value)
	{
		return -1;
	}

	return svs.clients[slot].state;
}

/* A player slot's address on the game's own network ("10.0.1.2"), for the gateway to tell its pages apart */
const char *HL_SlotAddress(int slot)
{
	static char buf[16];
	const byte *ip;

	if (HL_SlotState(slot) < 1)
	{
		return "0.0.0.0";
	}

	ip = svs.clients[slot].netchan.remote_address.ip;
	Com_sprintf(buf, sizeof(buf), "%d.%d.%d.%d", ip[0], ip[1], ip[2], ip[3]);
	return buf;
}

/* ign_say TEXT: a line in every player's chat area, as written (the gateway sends it already
   cleaned: no quotes, separators or line breaks), with the chat's sound */
static void HL_Say_f(void)
{
	if (sv.state != ss_game || Cmd_Argc() < 2)
	{
		return;
	}

	SV_BroadcastPrintf(PRINT_CHAT, "%s\n", Cmd_Args());
}

/* A save's name: letters, digits and _, as the menus' "save0" ... "save15"
   and "quick"; not "current" (the running unit's levels) */
static qboolean HL_SaveName(const char *s)
{
	int n;

	for (n = 0; s[n]; n++)
	{
		if (!((s[n] >= 'a' && s[n] <= 'z') || (s[n] >= 'A' && s[n] <= 'Z') ||
			  (s[n] >= '0' && s[n] <= '9') || s[n] == '_'))
		{
			return false;
		}
	}

	return n > 0 && n < 32 && strcmp(s, "current") != 0;
}

/* A name a save may be written to: the menus' slots, "save0" (the autosave)
   to "save15", and "quick", so a player's saves stay a bounded set on the
   gateway. Any existing save may still be loaded. */
static qboolean HL_SaveSlot(const char *s)
{
	if (strcmp(s, "quick") == 0)
	{
		return true;
	}

	if (strncmp(s, "save", 4) != 0 || !s[4])
	{
		return false;
	}

	if (!s[5])
	{
		return s[4] >= '0' && s[4] <= '9';
	}

	return s[4] == '1' && s[5] >= '0' && s[5] <= '5' && !s[6];
}

/* The browser client's loads so far, and whether the last was the autosave
   (save0), for the gateway's full loadout (HL_ServerLoads) */
static int hl_loads, hl_load_autosave;

/*
 * The browser client's save and load: it has no server of its own, so it
 * forwards them, and patch 04 offers the server each command neither it
 * nor the game knows. Single-player only. The name is checked here, as
 * SV_Savegame_f and SV_Loadgame_f go on after a bad one. Each runs on the
 * next frame from the command buffer, not while the client's packet is
 * being read: a load restarts the server.
 */
qboolean HL_ClientCommand(void)
{
	const char *cmd = Cmd_Argv(0);

	if (strcmp(cmd, "save") != 0 && strcmp(cmd, "load") != 0)
	{
		return false;
	}

	if (!Cvar_VariableValue("singleplayer") || maxclients->value != 1)
	{
		SV_ClientPrintf(sv_client, PRINT_HIGH, "Saves are for single-player games.\n");
	}
	else if (Cmd_Argc() != 2 || !HL_SaveName(Cmd_Argv(1)))
	{
		SV_ClientPrintf(sv_client, PRINT_HIGH, "Usage: %s <name> (letters, digits and _)\n", cmd);
	}
	else if (cmd[0] == 's' && !HL_SaveSlot(Cmd_Argv(1)))
	{
		SV_ClientPrintf(sv_client, PRINT_HIGH, "Saves go to the menu's slots: save1 to save15, or quick.\n");
	}
	else if (cmd[0] == 's')
	{
		Cbuf_AddText(va("hl_save %s\n", Cmd_Argv(1)));
	}
	else
	{
		hl_loads++;
		hl_load_autosave = strcmp(Cmd_Argv(1), "save0") == 0;
		Cbuf_AddText(va("load %s\n", Cmd_Argv(1)));
	}

	return true;
}

/* The browser client's loads so far, times 2, plus 1 when the last was the
   autosave (save0: the level as it began, which the Load menu offers after
   dying). The gateway gives its full loadout again for that one (GameServer) */
int HL_ServerLoads(void)
{
	return hl_loads * 2 + hl_load_autosave;
}

/* hl_save NAME: the server's save, with its messages ("Saving game...",
   "Can't savegame while dead!") sent to the player */
static void HL_Save_f(void)
{
	if (!svs.clients || svs.clients[0].state != cs_spawned)
	{
		SV_Savegame_f();
		return;
	}

	sv_client = &svs.clients[0];
	Com_BeginRedirect(RD_CLIENT, sv_outputbuf, SV_OUTPUTBUF_LENGTH, SV_FlushRedirect);
	SV_Savegame_f();
	Com_EndRedirect();
}

/* hl_player COMMAND...: a game command as the single player typed it, run only
   while the player is in the game. The gateway's full loadout ("give health",
   "give weapons", "give ammo", "give armor"; the game allows give in
   single-player) */
static void HL_Player_f(void)
{
	char text[256];

	if (!svs.clients || svs.clients[0].state != cs_spawned || Cmd_Argc() < 2)
	{
		return;
	}

	Q_strlcpy(text, Cmd_Args(), sizeof(text));
	sv_client = &svs.clients[0];
	sv_player = CL_EDICT(sv_client);
	Cmd_TokenizeString(text, false);
	ge->ClientCommand(sv_player);
}

/* menu_loadgame: the game's respawn in single-player (a dead player pressing any key) asks for
   the Load Game menu, as a command on the server's own command buffer, which on a dedicated
   server has no menus. Sent on to the player's client (the browser), which opens it, as the
   original game does */
static void HL_LoadMenu_f(void)
{
	if (!svs.clients || svs.clients[0].state != cs_spawned)
	{
		return;
	}

	MSG_WriteByte(&svs.clients[0].netchan.message, svc_stufftext);
	MSG_WriteString(&svs.clients[0].netchan.message, "menu_loadgame\n");
}

void HL_ServerInit(void)
{
	Cmd_AddCommand("hl_save", HL_Save_f);
	Cmd_AddCommand("hl_player", HL_Player_f);
	Cmd_AddCommand("ign_say", HL_Say_f);
	if (Cvar_VariableValue("dedicated"))
	{
		/* (an engine with a client of its own has the menu's command already) */
		Cmd_AddCommand("menu_loadgame", HL_LoadMenu_f);
	}
}
