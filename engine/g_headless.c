/*
 * Copyright (C) 2026 Mike Dillmann (DivCurl)
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or (at
 * your option) any later version. (Compiled with Yamagi's game code, which
 * is GPL v2 or later: see CREDITS.md.)
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 * g_headless.c -- the game's state as a short text report for the gateway
 * (q2_sv_report in sys_headless.c): the level, each player in the game, the
 * monsters near them, and the deaths since the last report. Compiled once per
 * game (baseq2, the mission packs, CTF) against that game's own headers, as
 * their structures differ. The game calls HL_Obituary and HL_MonsterKilled
 * (one line each, game patches) where it already prints an obituary and counts
 * a monster's death. Nothing here changes the game's state.
 *
 * The report: one line per item, fields separated by tabs, numbers in the
 * game's units (map units, degrees, seconds):
 *   L  time  killed_monsters  total_monsters  found_secrets  total_secrets  maxclients  map  level_name
 *   P  slot  address  alive  health  armor  armor_name  weapon  ammo  ammo_name  score
 *      x  y  z  yaw  pitch  speed  shells  bullets  cells  rockets  grenades  slugs
 *      max_shells  max_bullets  max_cells  max_rockets  max_grenades  max_slugs  firing
 *   M  x  y  class                    (a live monster within RADAR_RANGE of a player)
 *   K  slot  class                    (a player killed a monster; slot -1: something else did)
 *   O  victim  attacker  mod  class   (a player died; attacker -1: not a player, class says what)
 *   D  dropped                        (events lost since the last report: the queue was full)
 */

#include "header/local.h"

/* sv_headless.c: a player slot's state (3: in the game) and its address ("10.0.1.2") */
int HL_SlotState(int slot);
const char *HL_SlotAddress(int slot);

#define EVENTS 64
#define EVENT_LEN 96
#define RADAR_RANGE 2048
#define RADAR_MAX 32

static char events[EVENTS][EVENT_LEN];
static int event_head, event_count, events_dropped;

static void
HL_Event(const char *text)
{
	int i;

	if (event_count == EVENTS)
	{
		/* full: the oldest goes */
		event_head = (event_head + 1) % EVENTS;
		event_count--;
		events_dropped++;
	}

	i = (event_head + event_count) % EVENTS;
	Q_strlcpy(events[i], text, EVENT_LEN);
	event_count++;
}

static int
HL_Slot(edict_t *ent)
{
	if (!ent || !ent->client || ent < g_edicts + 1 || ent > g_edicts + game.maxclients)
	{
		return -1;
	}

	return (int)(ent - g_edicts) - 1;
}

/* A class name for the report: letters, digits and _ only */
static const char *
HL_Class(edict_t *ent)
{
	static char buf[40];
	const char *s = ent && ent->classname ? ent->classname : "";
	int n = 0;

	for (; *s && n < (int)sizeof(buf) - 1; s++)
	{
		if ((*s >= 'a' && *s <= 'z') || (*s >= 'A' && *s <= 'Z') || (*s >= '0' && *s <= '9') || *s == '_')
		{
			buf[n++] = *s;
		}
	}

	buf[n] = 0;
	return n ? buf : "unknown";
}

/* ClientObituary (game patch): a player died */
void
HL_Obituary(edict_t *self, edict_t *attacker)
{
	char text[EVENT_LEN];
	int victim = HL_Slot(self);

	if (victim < 0)
	{
		return;
	}

	snprintf(text, sizeof(text), "O\t%d\t%d\t%d\t%s", victim, HL_Slot(attacker),
			meansOfDeath & ~MOD_FRIENDLY_FIRE, HL_Class(attacker));
	HL_Event(text);
}

/* Killed (game patch): a monster that counts toward the level's total died */
void
HL_MonsterKilled(edict_t *targ, edict_t *attacker)
{
	char text[EVENT_LEN];

	snprintf(text, sizeof(text), "K\t%d\t%s", HL_Slot(attacker), HL_Class(targ));
	HL_Event(text);
}

/* Text without tabs, line breaks or anything past 7-bit ASCII */
static void
HL_Clean(char *out, int size, const char *in)
{
	int n = 0;

	for (; in && *in && n < size - 1; in++)
	{
		unsigned char c = (unsigned char)*in & 0x7f;
		out[n++] = (c < ' ' || c == 0x7f) ? ' ' : (char)c;
	}

	out[n] = 0;
}

static int
HL_Item(const char *name)
{
	gitem_t *it = FindItem(name);

	return it ? ITEM_INDEX(it) : 0;
}

static int
HL_Append(char *buf, int size, int used, const char *fmt, ...)
{
	va_list ap;
	int n;

	if (used >= size - 1)
	{
		return used;
	}

	va_start(ap, fmt);
	n = vsnprintf(buf + used, size - used, fmt, ap);
	va_end(ap);

	if (n < 0 || used + n >= size)
	{
		buf[used] = 0;   /* a line that doesn't fit is left out whole */
		return size;
	}

	return used + n;
}

/* The report (see the top of this file) into buf; returns its length */
int
HL_GameReport(char *buf, int size)
{
	static int shells, bullets, cells, rockets, grenades, slugs;
	char name[64], weapon[40], ammo_name[40], armor_name[40];
	int used = 0, i, j, radar = 0;
	edict_t *ent;

	buf[0] = 0;

	if (!g_edicts || game.maxclients < 1)
	{
		return 0;
	}

	if (!shells)
	{
		shells = HL_Item("Shells");
		bullets = HL_Item("Bullets");
		cells = HL_Item("Cells");
		rockets = HL_Item("Rockets");
		grenades = HL_Item("Grenades");
		slugs = HL_Item("Slugs");
	}

	HL_Clean(name, sizeof(name), level.level_name);
	used = HL_Append(buf, size, used, "L\t%.1f\t%d\t%d\t%d\t%d\t%d\t%s\t%s\n", level.time,
			level.killed_monsters, level.total_monsters, level.found_secrets, level.total_secrets,
			game.maxclients, level.mapname, name);

	for (i = 0; i < game.maxclients; i++)
	{
		gclient_t *cl;
		int armor, ammo = 0;

		ent = g_edicts + 1 + i;

		if (!ent->inuse || !ent->client || HL_SlotState(i) != 3)
		{
			continue;
		}

		cl = ent->client;
		armor = ArmorIndex(ent);
		HL_Clean(weapon, sizeof(weapon), cl->pers.weapon ? cl->pers.weapon->pickup_name : "");
		/* (an index the game set itself: Yamagi's game.num_items stays 0, so not that bound) */
		HL_Clean(ammo_name, sizeof(ammo_name), cl->ammo_index > 0 && cl->ammo_index < MAX_ITEMS ?
				itemlist[cl->ammo_index].pickup_name : "");
		HL_Clean(armor_name, sizeof(armor_name), armor > 0 ? itemlist[armor].pickup_name : "");

		if (cl->ammo_index > 0 && cl->ammo_index < MAX_ITEMS)
		{
			ammo = cl->pers.inventory[cl->ammo_index];
		}

		used = HL_Append(buf, size, used,
				"P\t%d\t%s\t%d\t%d\t%d\t%s\t%s\t%d\t%s\t%d\t%.0f\t%.0f\t%.0f\t%.1f\t%.1f\t%.0f"
				"\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%d\n",
				i, HL_SlotAddress(i), ent->deadflag == DEAD_NO && ent->health > 0, ent->health,
				armor > 0 ? cl->pers.inventory[armor] : 0, armor_name, weapon, ammo, ammo_name,
				cl->resp.score, ent->s.origin[0], ent->s.origin[1], ent->s.origin[2],
				cl->v_angle[YAW], cl->v_angle[PITCH],
				sqrt(ent->velocity[0] * ent->velocity[0] + ent->velocity[1] * ent->velocity[1]),
				cl->pers.inventory[shells], cl->pers.inventory[bullets], cl->pers.inventory[cells],
				cl->pers.inventory[rockets], cl->pers.inventory[grenades], cl->pers.inventory[slugs],
				cl->pers.max_shells, cl->pers.max_bullets, cl->pers.max_cells, cl->pers.max_rockets,
				cl->pers.max_grenades, cl->pers.max_slugs, cl->weaponstate == WEAPON_FIRING);
	}

	/* Live monsters near any player, for the radar */
	for (j = game.maxclients + 1; j < globals.num_edicts && radar < RADAR_MAX; j++)
	{
		ent = g_edicts + j;

		if (!ent->inuse || !(ent->svflags & SVF_MONSTER) || ent->deadflag != DEAD_NO || ent->health <= 0)
		{
			continue;
		}

		for (i = 0; i < game.maxclients; i++)
		{
			edict_t *p = g_edicts + 1 + i;
			float dx, dy;

			if (!p->inuse || !p->client || HL_SlotState(i) != 3)
			{
				continue;
			}

			dx = ent->s.origin[0] - p->s.origin[0];
			dy = ent->s.origin[1] - p->s.origin[1];

			if (dx * dx + dy * dy <= (float)RADAR_RANGE * RADAR_RANGE)
			{
				used = HL_Append(buf, size, used, "M\t%.0f\t%.0f\t%s\n", ent->s.origin[0],
						ent->s.origin[1], HL_Class(ent));
				radar++;
				break;
			}
		}
	}

	for (; event_count > 0; event_count--)
	{
		used = HL_Append(buf, size, used, "%s\n", events[event_head]);
		event_head = (event_head + 1) % EVENTS;
	}

	if (events_dropped)
	{
		used = HL_Append(buf, size, used, "D\t%d\n", events_dropped);
		events_dropped = 0;
	}

	return used < size ? used : size - 1;
}
