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
 * net_headless.c -- network driver (in place of Yamagi's
 * backends/unix/network.c). WASI has no sockets: a single-player game's
 * client and server talk over Quake II's own loopback, kept here as in
 * network.c. Packets to IPv4 addresses (numeric only, no DNS) go to the
 * host through the q2_net imports, which route them to other engines or
 * to browser clients.
 */

#include "common/header/common.h"

netadr_t net_local_adr;

#define MAX_LOOPBACK 4

typedef struct
{
	byte data[MAX_MSGLEN];
	int datalen;
} loopmsg_t;

typedef struct
{
	loopmsg_t msgs[MAX_LOOPBACK];
	int get, send;
} loopback_t;

static loopback_t loopbacks[2];

void NET_Init(void)
{
}

void NET_Shutdown(void)
{
}

void NET_Config(qboolean multiplayer)
{
}

void NET_Sleep(int msec)
{
}

qboolean NET_CompareAdr(netadr_t a, netadr_t b)
{
	if (a.type != b.type)
	{
		return false;
	}

	if (a.type == NA_LOOPBACK)
	{
		return true;
	}

	if (a.type == NA_IP)
	{
		return a.ip[0] == b.ip[0] && a.ip[1] == b.ip[1] &&
			a.ip[2] == b.ip[2] && a.ip[3] == b.ip[3] && a.port == b.port;
	}

	return false;
}

qboolean NET_CompareBaseAdr(netadr_t a, netadr_t b)
{
	if (a.type != b.type)
	{
		return false;
	}

	if (a.type == NA_LOOPBACK)
	{
		return true;
	}

	if (a.type == NA_IP)
	{
		return a.ip[0] == b.ip[0] && a.ip[1] == b.ip[1] &&
			a.ip[2] == b.ip[2] && a.ip[3] == b.ip[3];
	}

	return false;
}

qboolean NET_IsLocalAddress(netadr_t adr)
{
	return NET_CompareAdr(adr, net_local_adr);
}

char *NET_AdrToString(netadr_t a)
{
	static char s[64];

	switch (a.type)
	{
		case NA_LOOPBACK:
			Com_sprintf(s, sizeof(s), "loopback");
			break;
		case NA_IP:
			Com_sprintf(s, sizeof(s), "%i.%i.%i.%i:%i", a.ip[0], a.ip[1],
				a.ip[2], a.ip[3], BigShort(a.port));
			break;
		case NA_BROADCAST:
			Com_sprintf(s, sizeof(s), "255.255.255.255:%i", BigShort(a.port));
			break;
		default:
			Com_sprintf(s, sizeof(s), "invalid address type");
			break;
	}

	return s;
}

/* "localhost", or a numeric IPv4 address with an optional :port */
qboolean NET_StringToAdr(const char *s, netadr_t *a)
{
	int b[4], port = PORT_SERVER, n;
	char rest[16];

	memset(a, 0, sizeof(*a));

	if (!strcmp(s, "localhost"))
	{
		a->type = NA_LOOPBACK;
		return true;
	}

	n = sscanf(s, "%d.%d.%d.%d:%d%15s", &b[0], &b[1], &b[2], &b[3], &port, rest);

	if (n != 4 && n != 5)
	{
		return false;
	}

	for (n = 0; n < 4; n++)
	{
		if (b[n] < 0 || b[n] > 255)
		{
			return false;
		}
		a->ip[n] = (byte)b[n];
	}

	a->type = NA_IP;
	a->port = BigShort((short)port);
	return true;
}

static qboolean NET_GetLoopPacket(netsrc_t sock, netadr_t *net_from, sizebuf_t *net_message)
{
	int i;
	loopback_t *loop = &loopbacks[sock];

	if (loop->send - loop->get > MAX_LOOPBACK)
	{
		loop->get = loop->send - MAX_LOOPBACK;
	}

	if (loop->get >= loop->send)
	{
		return false;
	}

	i = loop->get & (MAX_LOOPBACK - 1);
	loop->get++;

	memcpy(net_message->data, loop->msgs[i].data, loop->msgs[i].datalen);
	net_message->cursize = loop->msgs[i].datalen;
	*net_from = net_local_adr;
	return true;
}

static void NET_SendLoopPacket(netsrc_t sock, int length, void *data, netadr_t to)
{
	int i;
	loopback_t *loop = &loopbacks[sock ^ 1];

	i = loop->send & (MAX_LOOPBACK - 1);
	loop->send++;

	memcpy(loop->msgs[i].data, data, length);
	loop->msgs[i].datalen = length;
}

/*
 * Packets to and from other hosts go through the host (Java), which routes
 * them: to other engines in the JVM, or to browser clients over a
 * WebSocket. Addresses are IPv4: ip packed as a.b.c.d -> 0xaabbccdd, port
 * in host order. sock is NS_CLIENT (0) or NS_SERVER (1).
 */
__attribute__((import_module("q2_net"), import_name("send")))
void q2_host_send(int sock, int ip, int port, const void *data, int len);

/* Writes the sender's ip and port to from[0], from[1]; returns the length, 0 for none */
__attribute__((import_module("q2_net"), import_name("recv")))
int q2_host_recv(int sock, void *buf, int maxlen, int *from);

qboolean NET_GetPacket(netsrc_t sock, netadr_t *net_from, sizebuf_t *net_message)
{
	int from[2];
	int n;

	if (NET_GetLoopPacket(sock, net_from, net_message))
	{
		return true;
	}

	n = q2_host_recv(sock, net_message->data, net_message->maxsize, from);

	if (n <= 0)
	{
		return false;
	}

	if (n >= net_message->maxsize)
	{
		Com_Printf("Oversize packet\n");
		return false;
	}

	memset(net_from, 0, sizeof(*net_from));
	net_from->type = NA_IP;
	net_from->ip[0] = (from[0] >> 24) & 0xff;
	net_from->ip[1] = (from[0] >> 16) & 0xff;
	net_from->ip[2] = (from[0] >> 8) & 0xff;
	net_from->ip[3] = from[0] & 0xff;
	net_from->port = BigShort((short)from[1]);
	net_message->cursize = n;
	return true;
}

void NET_SendPacket(netsrc_t sock, int length, void *data, netadr_t to)
{
	int ip;

	switch (to.type)
	{
		case NA_LOOPBACK:
			NET_SendLoopPacket(sock, length, data, to);
			break;

		case NA_IP:
		case NA_BROADCAST:
			ip = to.type == NA_BROADCAST ? -1 :
				(to.ip[0] << 24) | (to.ip[1] << 16) | (to.ip[2] << 8) | to.ip[3];
			q2_host_send(sock, ip, (unsigned short)BigShort(to.port), data, length);
			break;

		default:
			break;	/* no IPv6 or IPX */
	}
}
