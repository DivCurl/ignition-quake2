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
 * net_websocket.c -- the browser client's network transport.
 * Every non-loopback packet the client sends goes to the gateway over one
 * WebSocket (q2ws.js opens it), and every message from it is a packet from
 * the server. Quake II's own netchan runs on top, unchanged.
 */

#include <emscripten.h>
#include "common/header/common.h"

EM_JS(void, hl_ws_send, (const void *data, int len), {
	var ws = Module.q2ws;
	if (ws && ws.readyState === 1) {
		ws.send(HEAPU8.slice(data, data + len));
		Module.q2wsStats.up += len;
		Module.q2wsStats.packetsUp++;
	}
});

EM_JS(int, hl_ws_recv, (void *buf, int max), {
	var q = Module.q2wsQueue;
	if (!q || q.length === 0) return 0;
	var m = q.shift();
	var n = Math.min(m.length, max);
	HEAPU8.set(m.subarray(0, n), buf);
	return n;
});

static netadr_t hl_server_adr;
static qboolean hl_have_server;

/* Called by network.c (patches/04-websocket-net.patch) for every non-loopback packet */
void HL_WsSendPacket(netsrc_t sock, int length, void *data, netadr_t to)
{
	if (sock != NS_CLIENT)
	{
		return;	/* the browser never hosts a server for others */
	}

	hl_server_adr = to;
	hl_have_server = true;
	hl_ws_send(data, length);
}

qboolean HL_WsGetPacket(netsrc_t sock, netadr_t *net_from, sizebuf_t *net_message)
{
	int n;

	if (sock != NS_CLIENT || !hl_have_server)
	{
		return false;
	}

	n = hl_ws_recv(net_message->data, net_message->maxsize);

	if (n <= 0)
	{
		return false;
	}

	net_message->cursize = n;
	*net_from = hl_server_adr;	/* the only peer: the server we sent to */
	return true;
}
