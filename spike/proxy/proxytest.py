# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# The module behind a real reverse proxy: nginx (quake2-test-nginx, host port 18106) in front of
# quake2-test-proxy (18105), on the network quake2-test-proxynet with two client containers
# (quake2-test-client1 .21, client2 .22). For each nginx variant, with the proxy trusted and not:
# the address the gateway sees, forged X-Forwarded-For and X-Forwarded-Host, same-origin POSTs,
# the WebSocket's handshake; then lockouts per client and the connection log. Prints a line per
# check. Real games in a browser through the proxy: spike/proxy/browser.sh.
#
# Setup (Git Bash, from the repository; MSYS_NO_PATHCONV=1 for the docker cp):
#   docker network create --subnet 172.31.252.0/24 quake2-test-proxynet
#   scripts/setup-ignition-container.sh quake2-test-proxy --port 18105 -y
#   docker network connect --ip 172.31.252.5 quake2-test-proxynet quake2-test-proxy
#   docker run -d --name quake2-test-nginx --network quake2-test-proxynet --ip 172.31.252.10 -p 18106:80 nginx:1.27.5-alpine
#   for i in 1 2; do docker run -d --name quake2-test-client$i --network quake2-test-proxynet \
#     --ip 172.31.252.2$i python:3.13-alpine sleep infinity; docker cp spike/proxy/pc.py quake2-test-client$i:/pc.py; done
#   docker create --name quake2-test-haproxy --network quake2-test-proxynet --ip 172.31.252.11 haproxy:3.0.5-alpine   (for --haproxy)
#   docker cp spike/proxy/haproxy.cfg quake2-test-haproxy:/usr/local/etc/haproxy/haproxy.cfg; docker start quake2-test-haproxy
# Usage: python spike/proxy/proxytest.py [VARIANT...] [--no-lockouts] [--long] [--haproxy]   (the lockouts hold 5 minutes)
#        python spike/proxy/proxytest.py [--end-all] [--set VARIANT [--trust|--no-trust]]   (for browser.sh)
# --long: a long forged X-Forwarded-For and a long User-Agent through nginx; --haproxy: the forged
# X-Forwarded-For through HAProxy, which adds a line of its own rather than append to the client's.
# Afterwards: docker rm -f quake2-test-nginx quake2-test-haproxy quake2-test-client1 quake2-test-client2 quake2-test-proxy;
# docker network rm quake2-test-proxynet
import json, os, re, secrets, subprocess, sys, tempfile, time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import pc  # noqa: E402

ADMIN_PW = "proxy-test-pw"
PLAY_PW = "play-proxy-123"
NGINX_IP, C1, C2 = "172.31.252.10", "172.31.252.21", "172.31.252.22"
GW = "quake2-test-proxy"
HG = "http://127.0.0.1:18105/system/quake2/"      # the host, straight to the gateway
HN = "http://127.0.0.1:18106/system/quake2/"      # the host, through nginx
CN = "http://quake2-test-nginx/system/quake2/"    # a client container, through nginx
CG = "http://quake2-test-proxy:8088/system/quake2/"  # a client container, straight to the gateway
ORIGIN_HN, ORIGIN_CN = "http://127.0.0.1:18106", "http://quake2-test-nginx"
VARIANTS = {
    "default": "",
    "xfh": "        proxy_set_header X-Forwarded-Host $host;",
    "host": "        proxy_set_header Host $host;",
    "http_host": "        proxy_set_header Host $http_host;",
    "host_xfh": "        proxy_set_header Host $host;\n        proxy_set_header X-Forwarded-Host $http_host;",
    "recommended": "        proxy_set_header Host $http_host;\n        proxy_set_header X-Forwarded-Host $http_host;",
}
results = []
fails = 0


def env():
    return dict(os.environ, MSYS_NO_PATHCONV="1")


def run(where, reqs):
    if where == "host":
        return [pc.one(r) for r in reqs]
    out = subprocess.run(["docker", "exec", where, "python", "-I", "/pc.py", json.dumps(reqs)],
                         capture_output=True, text=True, env=env())
    if out.returncode != 0:
        raise RuntimeError(out.stderr)
    return json.loads(out.stdout)


def req(where, m, u, h=None, d=None):
    return run(where, [{"m": m, "u": u, "h": h or {}, "d": d}])[0]


def record(variant, trust, what, got, want):
    global fails
    ok = want is None or got == want
    if not ok:
        fails += 1
    results.append((variant, trust, what, got, want, ok))
    print("%-4s %-11s %-7s %-60s %s%s" % ("ok" if ok else "FAIL", variant, trust, what, got,
                                        "" if want is None or ok else "  (expected %s)" % want), flush=True)


def nginx(variant):
    conf = open(os.path.join(HERE, "nginx.conf.in")).read().replace("VARIANT_LINES", VARIANTS[variant])
    path = os.path.join(tempfile.gettempdir(), "quake2-proxy-default.conf")
    open(path, "w", newline="\n").write(conf)
    subprocess.run(["docker", "cp", path, "quake2-test-nginx:/etc/nginx/conf.d/default.conf"], check=True, env=env())
    subprocess.run(["docker", "exec", "quake2-test-nginx", "nginx", "-s", "reload"], check=True, capture_output=True, env=env())
    time.sleep(1.5)


# The admin, straight to the gateway
logs = subprocess.run(["docker", "logs", GW], capture_output=True, text=True, env=env())
codes = re.findall(r"setup code for the master password[^:]*: ([A-Z0-9-]+)", logs.stdout + logs.stderr)
r = req("host", "POST", HG + "admin/setup", d="code=%s&password=%s" % (codes[-1] if codes else "", ADMIN_PW))
if "q2admin" not in r["c"]:
    r = req("host", "POST", HG + "admin/login", d="password=" + ADMIN_PW)
ADMIN = r["c"]["q2admin"]
AC = {"Cookie": "q2admin=" + ADMIN}
st = json.loads(req("host", "GET", HG + "admin/state", AC)["b"])


def trust(on):
    r = req("host", "POST", HG + "connections/settings", AC, "keepDays=30&proxies=" + (NGINX_IP if on else ""))
    assert r["s"] == 200, r


def play(required):
    r = req("host", "POST", HG + "admin/settings", AC, "maxGames=%s&idleMinutes=%s&playRequired=%s&playPassword=%s"
            % (st["maxGames"], st["idleMinutes"], "true" if required else "false", PLAY_PW if required else ""))
    assert r["s"] == 200, r


def you(where, base, extra=None):
    r = req(where, "GET", base + "connections/state", dict(AC, **(extra or {})))
    j = json.loads(r["b"])
    return j["you"] + (" via " + j["via"] if j["via"] else "")


def passes(variant, on, port80):
    """Whether the fixed module should take a same-origin request through nginx in this setup. A
    host without a port is the default port (80 here), never another."""
    if variant in ("http_host", "recommended"):
        return True
    if variant == "host":
        return port80             # $host drops the port: the default port alone, trusted or not
    if variant == "host_xfh":
        return port80 or on       # X-Forwarded-Host ($http_host, port and all) from a trusted proxy
    if variant == "xfh":
        return on and port80      # Host rewritten; X-Forwarded-Host ($host, no port) from a trusted proxy
    return False                  # default: Host rewritten, nothing else


if "--end-all" in sys.argv:   # for browser.sh: the admin ends every game
    games = json.loads(req("host", "GET", HG + "health", AC)["b"]).get("games") or {}
    for g in games.get("games", []):
        print("ended %s (%s %s): %s" % (g["id"], g["mode"], g["map"],
              req("host", "POST", HG + "end", AC, "game=" + g["id"])["s"]))
if "--set" in sys.argv:   # for browser.sh: one nginx variant and the trust, then out
    nginx(sys.argv[sys.argv.index("--set") + 1])
    if "--trust" in sys.argv or "--no-trust" in sys.argv:
        trust("--trust" in sys.argv)
if "--set" in sys.argv or "--end-all" in sys.argv:
    sys.exit(0)

only = [a for a in sys.argv[1:] if not a.startswith("--")] or list(VARIANTS)
for variant in only:
    nginx(variant)
    for on in (False, True):
        t = "trusted" if on else "not"
        trust(on)
        # The address the gateway sees
        record(variant, t, "address: client1 via nginx", you("quake2-test-client1", CN), C1 + " via " + NGINX_IP if on else NGINX_IP)
        record(variant, t, "address: client1 via nginx, XFF 203.0.113.9 forged",
               you("quake2-test-client1", CN, {"X-Forwarded-For": "203.0.113.9"}), C1 + " via " + NGINX_IP if on else NGINX_IP)
        record(variant, t, "address: client1 straight, XFF forged", you("quake2-test-client1", CG, {"X-Forwarded-For": "203.0.113.9"}), C1)
        # Same-origin POSTs: the page's origin is where the browser addressed nginx. join with no
        # such match answers 404 once past the origin check, 403 when refused by it
        pid = secrets.token_hex(16)
        ck = {"Cookie": "q2browser=%s; q2player=%s" % (pid, pid)}
        ok18106 = passes(variant, on, False)
        ok80 = passes(variant, on, True)
        record(variant, t, "POST player/signout, Origin 127.0.0.1:18106",
               req("host", "POST", HN + "player/signout", dict(ck, Origin=ORIGIN_HN), "")["s"], 200 if ok18106 else 403)
        record(variant, t, "POST join, Origin 127.0.0.1:18106 (404: passed)",
               req("host", "POST", HN + "join", dict(ck, Origin=ORIGIN_HN), "match=none")["s"], 404 if ok18106 else 403)
        record(variant, t, "POST join, client1, Origin quake2-test-nginx (port 80)",
               req("quake2-test-client1", "POST", CN + "join", dict(ck, Origin=ORIGIN_CN), "match=none")["s"], 404 if ok80 else 403)
        record(variant, t, "POST player/signout, Origin evil.example", req("host", "POST", HN + "player/signout",
               dict(ck, Origin="http://evil.example"), "")["s"], 403)
        # A forged X-Forwarded-Host: believed only from the trusted proxy, and only when nginx
        # passes the client's own header on (variants that don't set one)
        forged_passes = on and variant in ("default", "host", "http_host")
        record(variant, t, "POST join, Origin evil + forged X-Forwarded-Host evil", req("host", "POST", HN + "join",
               dict(ck, **{"Origin": "http://evil.example", "X-Forwarded-Host": "evil.example"}), "match=none")["s"],
               404 if forged_passes else 403)
        record(variant, t, "POST join straight, Origin evil + forged X-Forwarded-Host", req("host", "POST", HG + "join",
               dict(ck, **{"Origin": "http://evil.example", "X-Forwarded-Host": "evil.example"}), "match=none")["s"], 403)
        # The WebSocket, through nginx (no game: the handshake alone)
        record(variant, t, "WebSocket handshake, Origin 127.0.0.1:18106",
               req("host", "WS", "ws://127.0.0.1:18106/system/quake2-ws?session=none", {"Origin": ORIGIN_HN})["s"], 101 if ok18106 else 403)
        record(variant, t, "WebSocket handshake, Origin evil.example",
               req("host", "WS", "ws://127.0.0.1:18106/system/quake2-ws?session=none", {"Origin": "http://evil.example"})["s"], 403)

# Long headers: a forged X-Forwarded-For past 4 KB can't hide the proxy's own entry, and a long
# User-Agent costs the gateway no more than a short one
if "--long" in sys.argv:
    nginx("recommended")
    trust(True)
    forged = ", ".join(["203.0.113.9"] * 400) + ", 203.0.113.77"
    record("long", "trusted", "address: client1 via nginx, 5 KB XFF forged",
           you("quake2-test-client1", CN, {"X-Forwarded-For": forged}), C1 + " via " + NGINX_IP)

    def timed(ua, n=10):
        t0 = time.time()
        codes = {req("host", "GET", HN, {"User-Agent": ua})["s"] for _ in range(n)}
        return codes, (time.time() - t0) * 1000 / n

    timed("warm-up/1.0", 3)
    short_codes, short_ms = timed("Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/142.0.0.0 Safari/537.36")
    long_codes, long_ms = timed("Mozilla/5.0 x Version/" + "1" * 7000 + "x")
    record("long", "trusted", "GET start page via nginx, 7,000-digit User-Agent", sorted(long_codes), [200])
    print("     long User-Agent %.0f ms a request, a short one %.0f ms" % (long_ms, short_ms))
    record("long", "trusted", "7,000-digit User-Agent costs under 50 ms more", long_ms < short_ms + 50, True)
    trust(False)

# HAProxy's option forwardfor adds a line of its own after the client's: a long forged first line
# must not push it out
if "--haproxy" in sys.argv:
    HAPROXY_IP = "172.31.252.11"
    CH = "http://quake2-test-haproxy/system/quake2/"
    r = req("host", "POST", HG + "connections/settings", AC, "keepDays=30&proxies=" + HAPROXY_IP)
    assert r["s"] == 200, r
    record("haproxy", "trusted", "address: client1 via HAProxy", you("quake2-test-client1", CH), C1 + " via " + HAPROXY_IP)
    record("haproxy", "trusted", "address: client1 via HAProxy, XFF forged",
           you("quake2-test-client1", CH, {"X-Forwarded-For": "203.0.113.77"}), C1 + " via " + HAPROXY_IP)
    forged = ", ".join(["203.0.113.9"] * 400) + ", 203.0.113.77"
    record("haproxy", "trusted", "address: client1 via HAProxy, 5 KB XFF forged",
           you("quake2-test-client1", CH, {"X-Forwarded-For": forged}), C1 + " via " + HAPROXY_IP)
    trust(False)

# Lockouts per client: the play password, five wrong guesses from client1 through nginx
if "--no-lockouts" not in sys.argv:
    nginx("recommended")
    for on in (True, False):
        t = "trusted" if on else "not"
        trust(on)
        play(True)
        codes = [req("quake2-test-client1", "POST", CN + "auth", d="password=wrong-%d-guess" % i)["s"] for i in range(5)]
        record("lockout", t, "client1: five wrong play passwords", ",".join(map(str, codes)), "401,401,401,401,401")
        record("lockout", t, "client1: a sixth guess", req("quake2-test-client1", "POST", CN + "auth", d="password=sixth-guess")["s"], 429)
        record("lockout", t, "client2 through nginx: the right password",
               req("quake2-test-client2", "POST", CN + "auth", d="password=" + PLAY_PW)["s"], 200 if on else 429)
        if on:   # client1 is locked out by its own address: forging X-Forwarded-For doesn't help
            record("lockout", t, "client1 straight, XFF forged: the right password",
                   req("quake2-test-client1", "POST", CG + "auth", {"X-Forwarded-For": "198.51.100.7"}, "password=" + PLAY_PW)["s"], 429)
            record("lockout", t, "client1 via nginx, XFF forged: the right password",
                   req("quake2-test-client1", "POST", CN + "auth", {"X-Forwarded-For": "198.51.100.7"}, "password=" + PLAY_PW)["s"], 429)
        play(False)
    # The connection log: a visit from client2 through nginx (trusted) is logged with its address
    trust(True)
    pid = secrets.token_hex(16)
    req("quake2-test-client2", "GET", CN, {"Cookie": "q2browser=" + pid})
    rows = json.loads(req("host", "GET", HG + "connections/list?address=" + C2, AC)["b"])["rows"]
    rows = [r for r in rows if r["addr"] == C2]
    record("log", "trusted", "connection log: client2's visit", rows[0]["addr"] + " via " + rows[0]["via"] if rows else "none",
           C2 + " via " + NGINX_IP)
    trust(False)

print("failed", fails)
sys.exit(1 if fails else 0)
