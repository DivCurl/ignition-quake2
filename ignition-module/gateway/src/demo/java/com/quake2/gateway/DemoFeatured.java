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
 */

package com.quake2.gateway;

import com.inductiveautomation.ignition.common.BasicDataset;
import com.inductiveautomation.ignition.common.config.BasicBoundPropertySet;
import com.inductiveautomation.ignition.common.config.PropertyValue;
import com.inductiveautomation.ignition.common.model.values.QualityCode;
import com.inductiveautomation.ignition.common.sqltags.model.types.DataType;
import com.inductiveautomation.ignition.common.tags.config.properties.WellKnownTagProps;
import com.inductiveautomation.ignition.gateway.tags.managed.ManagedTagProvider;
import com.quake2.headless.GameServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Demo build only: one player's numbers in [GameQuake2]Featured/, the player whose game is on the
 * presenter's screen (the play page of the browser that said so, {@link #claim}; else the demo
 * match's first player, else the first game's). From the games' reports (engine/g_headless.c),
 * which come 5 times a second: where the player looks, how fast and where they are, and the radar,
 * go out at that rate (the dashboard's compass and radar); the rest once a second, each tag only
 * when it changed. No names: Label is "Player 1".
 * <p>
 * It also keeps what the demo plant follows ({@link Snapshot}): the player's movement,
 * firing, health, ammo, deaths and kills, and the level (DemoDrive maps them onto the plant).
 */
final class DemoFeatured {

    private static final Logger logger = LoggerFactory.getLogger("Quake2.Demo");
    static final String DOC = "The featured player: the game on the presenter's screen.";
    /** A game's report older than this: the game isn't reporting (paused, between levels) */
    static final long STALE_MS = 3000;

    /** The featured player now, for the plant's drive (null fields: nobody featured). */
    static final class Snapshot {
        boolean featured, inLevel, alive, firing;
        double speed;
        int health, ammo, ammoMax;
        /** The weapon uses no ammo (the blaster) */
        boolean noAmmo;
        String map = "", mode = "", weapon = "";
        /** Kills and deaths of the featured player since the module started following them */
        int kills, deaths;
        /** How the featured player last died ("killed by a Gunner", "fell", "suicide"), "" before any death */
        String lastDeath = "";
        /** A deathmatch's frag limit reached: the round is over */
        boolean roundOver;
        /** The level's clock (s): going back, the level restarted */
        double levelTime;
    }

    /** What one game's reports have shown (the game's thread writes, the timers read: under this). */
    private static final class GameState {
        GameReports.Report last;
        String mode = "", game = "baseq2";
        int fragLimit, timeLimit;
        /** Kills and deaths by address, and how each last died */
        final Map<String, int[]> kd = new HashMap<>();
        final Map<String, String> lastDeath = new HashMap<>();
        boolean firstReport = true;
    }

    private final Map<String, GameState> games = new HashMap<>();
    /** The featured browser: its id, then its game and address once its WebSocket joined */
    private volatile String featuredBrowser, featuredGame, featuredAddress;
    private final Map<String, String[]> links = new HashMap<>();   // browser -> {game, address}
    private ManagedTagProvider provider;
    private final Map<String, Object> written = new HashMap<>();
    private double yawSmooth = Double.NaN, lastHeading;
    private long lastSlow;
    // The fast tags' cost, for the log once a minute
    private long fastWrites, fastNanos, fastSince = System.currentTimeMillis();
    /** The player followed last (game/address): a new one starts the compass's smoothing again */
    private String followed = "";

    void configure(ManagedTagProvider p) {
        provider = p;
        for (String n : new String[] {"Label", "Mode", "Weapon", "AmmoType", "ArmorType", "Map", "LevelName"}) {
            tag(n, DataType.String);
        }
        for (String n : new String[] {"Slot", "Health", "Armor", "Ammo", "Frags", "Kills", "Deaths", "MonstersKilled",
                "MonstersTotal", "SecretsFound", "SecretsTotal", "LevelTime", "TimeLeft"}) {
            tag(n, DataType.Int4);
        }
        for (String a : GameReports.AMMO_TYPES) {
            tag("AmmoByType/" + a, DataType.Int4);
            tag("AmmoByType/" + a + "Max", DataType.Int4);
        }
        tag("Alive", DataType.Boolean);
        tag("Firing", DataType.Boolean);
        for (String n : new String[] {"KD", "Yaw", "YawSmooth", "Pitch", "Speed", "PosX", "PosY"}) {
            tag(n, DataType.Float4);
        }
        tag("Radar", DataType.DataSet);
        tag("_Info/About", DataType.String);
        tag("_Info/FastRateHz", DataType.Float4);
        none();
    }

    private void tag(String name, DataType type) {
        provider.configureTag("Featured/" + name, new BasicBoundPropertySet(new PropertyValue(WellKnownTagProps.DataType, type),
                new PropertyValue(WellKnownTagProps.Documentation, DOC)));
    }

    // ---------------------------------------------------------------- who is featured

    /** A play page said its browser is the one on screen. */
    synchronized void claim(String browser) {
        featuredBrowser = browser;
        String[] l = links.get(browser);
        featuredGame = l == null ? null : l[0];
        featuredAddress = l == null ? null : l[1];
    }

    synchronized void linked(String game, String browser, String address) {
        if (links.size() > 500) {
            links.clear();
        }
        String host = GameReports.host(address);
        links.put(browser, new String[] {game, host});
        if (browser.equals(featuredBrowser)) {
            featuredGame = game;
            featuredAddress = host;
        }
    }

    /** The game the panel follows: the featured browser's while it runs, else the given one (the demo match), else the first. */
    String gameToFollow(String demoMatch, List<GameServer> running) {
        String f = featuredGame;
        String first = null;
        boolean demoRuns = false;
        for (GameServer g : running) {
            if (g.id().equals(f)) {
                return f;
            }
            if (g.id().equals(demoMatch)) {
                demoRuns = true;
            }
            if (first == null) {
                first = g.id();
            }
        }
        return demoRuns ? demoMatch : first;
    }

    // ---------------------------------------------------------------- reports in (a game's thread)

    void report(GameServer g, GameReports.Report r) {
        synchronized (this) {
            GameState s = games.computeIfAbsent(g.id(), k -> new GameState());
            s.last = r;
            s.game = g.game();
            s.fragLimit = g.mode() == GameServer.Mode.DEATHMATCH ? g.fragLimit() : 0;
            s.timeLimit = g.mode() == GameServer.Mode.DEATHMATCH ? g.timeLimit() : 0;
            s.mode = g.mode() == GameServer.Mode.SINGLE ? "single player" : g.game().equals("ctf") ? "ctf"
                    : g.mode() == GameServer.Mode.COOP ? "co-op" : "deathmatch";
            if (s.firstReport) {   // what came before isn't news
                s.firstReport = false;
                return;
            }
            for (String[] e : r.events) {
                try {
                    if (e[0].equals("K")) {
                        GameReports.Player p = bySlot(r, Integer.parseInt(e[1]));
                        if (p != null) {
                            s.kd.computeIfAbsent(p.address, k -> new int[2])[0]++;
                        }
                    } else if (e[0].equals("O")) {
                        int victim = Integer.parseInt(e[1]), attacker = Integer.parseInt(e[2]);
                        GameReports.Player v = bySlot(r, victim), a = bySlot(r, attacker);
                        if (v != null) {
                            s.kd.computeIfAbsent(v.address, k -> new int[2])[1]++;
                            String cls = e[4], weapon = GameReports.weapon(g.game(), Integer.parseInt(e[3]));
                            s.lastDeath.put(v.address, attacker >= 0 && attacker != victim ? "killed by a player"
                                    : cls.startsWith("monster_") || cls.equals("misc_insane") || cls.equals("turret_driver")
                                    ? "killed by " + article(GameReports.monster(cls))
                                    : attacker == victim && !weapon.isEmpty() ? "killed by their own " + weapon
                                    : GameReports.cause(g.game(), Integer.parseInt(e[3]), false));
                        }
                        if (a != null && attacker != victim && g.mode() == GameServer.Mode.DEATHMATCH) {
                            s.kd.computeIfAbsent(a.address, k -> new int[2])[0]++;
                        }
                    }
                } catch (RuntimeException ex) {
                    // a malformed line: skipped
                }
            }
            if (s.kd.size() > 64) {
                s.kd.clear();
            }
        }
    }

    private static String article(String name) {
        return ("AEIOU".indexOf(Character.toUpperCase(name.charAt(0))) >= 0 ? "an " : "a ") + name;
    }

    private static GameReports.Player bySlot(GameReports.Report r, int slot) {
        for (GameReports.Player p : r.players) {
            if (p.slot == slot) {
                return p;
            }
        }
        return null;
    }

    /** Games that ended: forgotten. */
    synchronized void retain(List<String> running) {
        games.keySet().retainAll(running);
    }

    // ---------------------------------------------------------------- tags out (the demo's timer)

    /** The featured player in a game's last report, or null. */
    private GameReports.Player pick(GameState s) {
        GameReports.Report r = s.last;
        if (r == null || r.players.isEmpty()) {
            return null;
        }
        String addr = featuredAddress;
        GameReports.Player me = null;
        for (GameReports.Player p : r.players) {
            if (p.address.equals(addr)) {
                return p;
            }
            if (me == null || p.slot < me.slot) {
                me = p;
            }
        }
        return me;
    }

    /**
     * 5 times a second: the followed game's featured player into the tags (the fast ones now, the
     * rest once a second), and the snapshot the plant is driven by.
     */
    synchronized Snapshot publish(String game) {
        Snapshot snap = new Snapshot();
        long now = System.currentTimeMillis();
        Date when = new Date(now);
        GameState s = game == null ? null : games.get(game);
        GameReports.Report r = s == null ? null : s.last;
        GameReports.Player me = s == null ? null : pick(s);
        if (r == null || now - r.at > STALE_MS) {
            me = null;
        }
        if (me == null) {
            if (now - lastSlow >= 1000) {
                lastSlow = now;
                defaults(when);
                if (r != null && now - r.at <= STALE_MS) {
                    levelTags(s, r, when);
                } else {
                    noLevel(when);
                }
            }
            snap.map = r == null ? "" : r.map;
            return snap;
        }
        String who = game + "/" + me.address;
        if (!who.equals(followed)) {
            followed = who;
            yawSmooth = Double.NaN;
        }
        long t0 = System.nanoTime();
        int writes = 0;
        // Fast: where the player looks and moves. Compass heading: 0 = the map's north (+Y), 90 =
        // east (+X), clockwise; the engine's yaw is 0 along +X, counterclockwise
        double heading = ((90.0 - me.yaw) % 360.0 + 360.0) % 360.0;
        if (Double.isNaN(yawSmooth)) {
            yawSmooth = heading;
        } else {
            double d = ((heading - lastHeading) % 360.0 + 540.0) % 360.0 - 180.0;   // the shorter way round
            yawSmooth += d;
        }
        lastHeading = heading;
        writes += put("Yaw", (float) Math.round(heading * 10) / 10f, when);
        writes += put("YawSmooth", (float) Math.round(yawSmooth * 10) / 10f, when);
        writes += put("Pitch", (float) Math.round(-me.pitch * 10) / 10f, when);   // up is positive
        writes += put("Speed", (float) Math.round(me.speed), when);
        writes += put("PosX", (float) Math.round(me.x), when);
        writes += put("PosY", (float) Math.round(me.y), when);
        writes += put("Firing", me.firing, when);
        writes += putDataset("Radar", radar(r, me), when);
        fastNanos += System.nanoTime() - t0;
        fastWrites += writes;
        int[] kd = s.kd.getOrDefault(me.address, new int[2]);
        if (now - lastSlow >= 1000) {
            lastSlow = now;
            put("Label", "Player 1", when);
            put("Slot", me.slot, when);
            put("Alive", me.alive, when);
            put("Health", Math.max(0, me.health), when);
            put("Armor", Math.max(0, me.armor), when);
            put("ArmorType", me.armor <= 0 ? "none" : me.armorName.toLowerCase(Locale.ROOT).replace(" armor", ""), when);
            put("Weapon", me.alive ? me.weapon : "", when);
            put("Ammo", me.ammoName.isEmpty() ? 0 : Math.max(0, me.ammo), when);
            put("AmmoType", me.ammoName, when);
            for (int i = 0; i < 6; i++) {
                put("AmmoByType/" + GameReports.AMMO_TYPES[i], me.ammoByType[i], when);
                put("AmmoByType/" + GameReports.AMMO_TYPES[i] + "Max", me.ammoMax[i], when);
            }
            put("Frags", me.score, when);
            put("Kills", kd[0], when);
            put("Deaths", kd[1], when);
            put("KD", (float) (Math.round(kd[0] * 100.0 / Math.max(1, kd[1])) / 100.0), when);
            levelTags(s, r, when);
        }
        if (now - fastSince >= 60_000) {
            double secs = (now - fastSince) / 1000.0;
            logger.info("Quake II demo: featured player's fast tags: {} writes in {} s ({} a second), {} us of writing a second",
                    fastWrites, (long) secs, String.format(Locale.ROOT, "%.1f", fastWrites / secs),
                    String.format(Locale.ROOT, "%.0f", fastNanos / 1000.0 / secs));
            fastWrites = 0;
            fastNanos = 0;
            fastSince = now;
        }

        snap.featured = true;
        snap.inLevel = true;
        snap.alive = me.alive;
        snap.firing = me.firing && me.alive;
        snap.speed = me.alive ? me.speed : 0;
        snap.health = me.health;
        snap.map = r.map;
        snap.levelTime = r.time;
        snap.mode = s.mode;
        snap.kills = kd[0];
        snap.deaths = kd[1];
        snap.lastDeath = s.lastDeath.getOrDefault(me.address, "");
        snap.weapon = me.weapon;
        snap.noAmmo = me.ammoName.isEmpty();
        snap.ammo = Math.max(0, me.ammo);
        snap.ammoMax = 0;
        for (int i = 0; i < 6; i++) {
            if (GameReports.AMMO_TYPES[i].equalsIgnoreCase(me.ammoName)) {
                snap.ammoMax = me.ammoMax[i];
            }
        }
        if (snap.ammoMax <= 0) {
            snap.ammoMax = Math.max(1, snap.ammo);
        }
        if (s.fragLimit > 0) {
            for (GameReports.Player p : r.players) {
                snap.roundOver |= p.score >= s.fragLimit;
            }
        }
        return snap;
    }

    /** The level's own numbers: its map and name, the time in it and left, monsters and secrets. */
    private void levelTags(GameState s, GameReports.Report r, Date when) {
        put("Mode", s.mode, when);
        put("Map", r.map, when);
        put("LevelName", r.levelName, when);
        put("LevelTime", (int) r.time, when);
        int timeLeft = s.timeLimit > 0 ? Math.max(0, s.timeLimit * 60 - (int) r.time) : -1;
        put("TimeLeft", timeLeft, when);
        put("MonstersKilled", r.monstersKilled, when);
        put("MonstersTotal", r.monstersTotal, when);
        put("SecretsFound", r.secretsFound, when);
        put("SecretsTotal", r.secretsTotal, when);
        put("_Info/About", "The player on the presenter's screen, from the game's server.", when);
        put("_Info/FastRateHz", 5.0f, when);
    }

    /** Nobody featured: the player's tags at rest, Good quality (Label says so). */
    private void defaults(Date when) {
        put("Label", "No player yet", when);
        put("Slot", 0, when);
        put("Alive", false, when);
        put("Firing", false, when);
        put("Health", 0, when);
        put("Armor", 0, when);
        put("ArmorType", "", when);
        put("Weapon", "", when);
        put("Ammo", 0, when);
        put("AmmoType", "", when);
        for (String a : GameReports.AMMO_TYPES) {
            put("AmmoByType/" + a, 0, when);
            put("AmmoByType/" + a + "Max", 0, when);
        }
        put("Frags", 0, when);
        put("Kills", 0, when);
        put("Deaths", 0, when);
        put("KD", 0f, when);
        put("Yaw", 0f, when);
        put("YawSmooth", 0f, when);
        put("Pitch", 0f, when);
        put("Speed", 0f, when);
        put("PosX", 0f, when);
        put("PosY", 0f, when);
        putDataset("Radar", radar(null, null), when);
        yawSmooth = Double.NaN;
        followed = "";
    }

    private void noLevel(Date when) {
        put("Mode", "", when);
        put("Map", "", when);
        put("LevelName", "", when);
        put("LevelTime", 0, when);
        put("TimeLeft", -1, when);
        put("MonstersKilled", 0, when);
        put("MonstersTotal", 0, when);
        put("SecretsFound", 0, when);
        put("SecretsTotal", 0, when);
    }

    /** No game to follow: the tags at rest (Good quality, Label "No player yet"). */
    synchronized void none() {
        if (provider == null) {
            return;
        }
        Date when = new Date();
        defaults(when);
        noLevel(when);
    }

    /**
     * What is around the featured player: other players and live monsters, as offsets in map units
     * (+Y north), with their kind ("player", "monster") and whether they're alive.
     */
    private static BasicDataset radar(GameReports.Report r, GameReports.Player me) {
        List<Object[]> rows = new ArrayList<>();
        if (r != null && me != null) {
            for (GameReports.Player p : r.players) {
                if (p != me) {
                    rows.add(new Object[] {(double) Math.round(p.x - me.x), (double) Math.round(p.y - me.y), "player", p.alive});
                }
            }
            for (GameReports.Monster mo : r.monsters) {
                rows.add(new Object[] {(double) Math.round(mo.x - me.x), (double) Math.round(mo.y - me.y), "monster", true});
            }
        }
        int n = rows.size();
        Object[] dx = new Object[n], dy = new Object[n], kind = new Object[n], alive = new Object[n];
        for (int i = 0; i < n; i++) {
            Object[] row = rows.get(i);
            dx[i] = row[0];
            dy[i] = row[1];
            kind[i] = row[2];
            alive[i] = row[3];
        }
        return new BasicDataset(new String[] {"DX", "DY", "Kind", "Alive"}, new Class<?>[] {Double.class, Double.class, String.class, Boolean.class},
                new Object[][] {dx, dy, kind, alive});
    }

    private int put(String name, Object value, Date when) {
        if (written.containsKey(name) && Objects.equals(written.get(name), value)) {
            return 0;
        }
        provider.updateValue("Featured/" + name, value, QualityCode.Good, when);
        written.put(name, value);
        return 1;
    }

    private int putDataset(String name, BasicDataset d, Date when) {
        StringBuilder sb = new StringBuilder();
        for (int r = 0; r < d.getRowCount(); r++) {
            for (int c = 0; c < d.getColumnCount(); c++) {
                sb.append(d.getValueAt(r, c)).append(',');
            }
        }
        String key = sb.toString();
        if (Objects.equals(written.get(name), key)) {
            return 0;
        }
        provider.updateValue("Featured/" + name, d, QualityCode.Good, when);
        written.put(name, key);
        return 1;
    }

    /** The featured browser's game (null: none claimed, or not linked yet). */
    String featuredGame() {
        return featuredGame;
    }
}
