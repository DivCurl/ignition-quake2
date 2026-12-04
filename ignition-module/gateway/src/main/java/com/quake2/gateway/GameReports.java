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

import com.quake2.headless.GameServer;
import com.quake2.headless.GameServers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * The games' reports (engine/g_headless.c: the level, the players in it, the monsters near them,
 * the deaths since the last report), taken from each game a few times a second while anyone needs
 * them: the {@link GameTags} while the admin has them on, or the build's {@link Extension}. Off
 * otherwise, at no cost to the games. A report arrives on its game's thread and is only read here:
 * matches' events go to the tags' queue, the last report is kept for the extension. Once a second
 * the tags are flushed with the running matches.
 * <p>
 * Event texts name no one: "A player", unless the admin turned on names and the player signed in.
 */
final class GameReports implements GameServer.Reports {

    private static final Logger logger = LoggerFactory.getLogger("Quake2.GameReports");

    /** One report, parsed. */
    static final class Report {
        final long at = System.currentTimeMillis();
        /** The report as the engine wrote it */
        String text = "";
        double time;
        int monstersKilled, monstersTotal, secretsFound, secretsTotal, maxClients;
        String map = "", levelName = "";
        final List<Player> players = new ArrayList<>();
        final List<Monster> monsters = new ArrayList<>();
        final List<String[]> events = new ArrayList<>();
    }

    /** A player in the game, by slot. */
    static final class Player {
        int slot, health, armor, ammo, score;
        /** firing: the weapon in its firing frames at the report */
        boolean alive, firing;
        String address = "", armorName = "", weapon = "", ammoName = "";
        double x, y, z, yaw, pitch, speed;
        /** Shells, bullets, cells, rockets, grenades, slugs, and their maximums */
        final int[] ammoByType = new int[6], ammoMax = new int[6];
    }

    /** A live monster near a player. */
    static final class Monster {
        double x, y;
        String cls = "";
    }

    static final String[] AMMO_TYPES = {"Shells", "Bullets", "Cells", "Rockets", "Grenades", "Slugs"};

    /** What a match's reports have shown so far (its game's thread only). */
    private static final class Seen {
        final Set<Integer> slots = new HashSet<>();
        String map = "";
        boolean first = true, limitSaid;
        volatile Report last;
    }

    private final Quake2Module module;
    private volatile GameTags tags;
    private final Map<String, Seen> seen = new ConcurrentHashMap<>();
    /** Signed-in players' names by game and address ("10.0.1.2"), for event texts with names on */
    private final Map<String, String> signedNames = new ConcurrentHashMap<>();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "Quake2-GameReports");
        t.setDaemon(true);
        return t;
    });
    private volatile boolean on;

    GameReports(Quake2Module module) {
        this.module = module;
    }

    void tags(GameTags t) {
        tags = t;
    }

    GameTags tags() {
        return tags;
    }

    void start() {
        timer.scheduleWithFixedDelay(this::tick, 1, 1, TimeUnit.SECONDS);
    }

    void stop() {
        timer.shutdownNow();
        GameServer.reports(null);
    }

    /** A play page's link to a game: the sign-in name its player has (null: anonymous). */
    void linked(String game, String address, String signedName) {
        String key = game + "/" + host(address);
        if (signedName == null || signedName.isEmpty()) {
            signedNames.remove(key);
        } else {
            if (signedNames.size() > 2000) {
                signedNames.clear();
            }
            signedNames.put(key, signedName);
        }
    }

    /** The last report from a game (null: none yet, or reports are off). */
    Report last(String game) {
        Seen s = seen.get(game);
        return s == null ? null : s.last;
    }

    /** "10.0.1.2:27901" to "10.0.1.2" */
    static String host(String address) {
        int i = address == null ? -1 : address.indexOf(':');
        return i < 0 ? String.valueOf(address) : address.substring(0, i);
    }

    // ---------------------------------------------------------------- a report in (a game's thread)

    @Override
    public void report(GameServer g, String text) {
        Report r = parse(text);
        if (r == null) {
            return;
        }
        Seen s = seen.computeIfAbsent(g.id(), k -> new Seen());
        s.last = r;
        if (g.mode() != GameServer.Mode.SINGLE) {
            matchEvents(g, s, r);
        }
        s.first = false;
        Extension x = GatewayHook.extension();
        if (x != null) {
            x.report(g, r);
        }
    }

    static Report parse(String text) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        Report r = new Report();
        r.text = text;
        try {
            for (String line : text.split("\n")) {
                String[] f = line.split("\t", -1);
                switch (f[0]) {
                    case "L":
                        if (f.length >= 9) {
                            r.time = Double.parseDouble(f[1]);
                            r.monstersKilled = Integer.parseInt(f[2]);
                            r.monstersTotal = Integer.parseInt(f[3]);
                            r.secretsFound = Integer.parseInt(f[4]);
                            r.secretsTotal = Integer.parseInt(f[5]);
                            r.maxClients = Integer.parseInt(f[6]);
                            r.map = f[7];
                            r.levelName = f[8].trim();
                        }
                        break;
                    case "P":
                        if (f.length >= 29) {
                            Player p = new Player();
                            p.slot = Integer.parseInt(f[1]);
                            p.address = f[2];
                            p.alive = f[3].equals("1");
                            p.health = Integer.parseInt(f[4]);
                            p.armor = Integer.parseInt(f[5]);
                            p.armorName = f[6];
                            p.weapon = f[7];
                            p.ammo = Integer.parseInt(f[8]);
                            p.ammoName = f[9];
                            p.score = Integer.parseInt(f[10]);
                            p.x = Double.parseDouble(f[11]);
                            p.y = Double.parseDouble(f[12]);
                            p.z = Double.parseDouble(f[13]);
                            p.yaw = Double.parseDouble(f[14]);
                            p.pitch = Double.parseDouble(f[15]);
                            p.speed = Double.parseDouble(f[16]);
                            for (int i = 0; i < 6; i++) {
                                p.ammoByType[i] = Integer.parseInt(f[17 + i]);
                                p.ammoMax[i] = Integer.parseInt(f[23 + i]);
                            }
                            p.firing = f.length > 29 && f[29].equals("1");
                            r.players.add(p);
                        }
                        break;
                    case "M":
                        if (f.length >= 4) {
                            Monster m = new Monster();
                            m.x = Double.parseDouble(f[1]);
                            m.y = Double.parseDouble(f[2]);
                            m.cls = f[3];
                            r.monsters.add(m);
                        }
                        break;
                    case "K":
                    case "O":
                    case "D":
                        r.events.add(f);
                        break;
                    default:
                        break;
                }
            }
        } catch (RuntimeException e) {
            return null;   // a report cut short: the next one comes in 200 ms
        }
        return r;
    }

    /** A match's report into its events: kills, deaths, players joining and leaving, levels, the frag limit. */
    private void matchEvents(GameServer g, Seen s, Report r) {
        GameTags t = tags;
        boolean publish = t != null && t.enabled();
        Set<Integer> now = new HashSet<>();
        for (Player p : r.players) {
            now.add(p.slot);
        }
        if (s.first) {   // what came before isn't news: the events may be old
            s.slots.addAll(now);
            s.map = r.map;
            return;
        }
        if (!r.map.equals(s.map)) {
            s.map = r.map;
            s.limitSaid = false;
            String title = r.levelName.isEmpty() ? "" : " (" + r.levelName + ")";
            if (publish) {
                post(t, g, g.mode() == GameServer.Mode.COOP ? "level_started" : "map_started",
                        g.mode() == GameServer.Mode.COOP ? "Level " + r.map + title + " started"
                                : "New round on " + r.map + title + " (the frags start over)");
            }
        }
        if (!publish) {
            s.slots.clear();
            s.slots.addAll(now);
            return;
        }
        for (Player p : r.players) {
            if (!s.slots.contains(p.slot)) {
                post(t, g, "joined", cap(who(g, r, p.slot)) + " joined on " + r.map);
            }
        }
        for (Integer slot : s.slots) {
            if (!now.contains(slot)) {
                post(t, g, "left", cap(who(g, null, slot)) + " left");
            }
        }
        s.slots.clear();
        s.slots.addAll(now);
        for (String[] e : r.events) {
            try {
                event(t, g, r, e);
            } catch (RuntimeException ex) {
                // a malformed line: skipped
            }
        }
        int limit = g.fragLimit();
        if (g.mode() == GameServer.Mode.DEATHMATCH && limit > 0 && !s.limitSaid) {
            for (Player p : r.players) {
                if (p.score >= limit) {
                    s.limitSaid = true;
                    post(t, g, "frag_limit", "Frag limit (" + limit + ") reached on " + r.map);
                    break;
                }
            }
        }
    }

    private void event(GameTags t, GameServer g, Report r, String[] e) {
        switch (e[0]) {
            case "K": {   // a player killed a monster
                int slot = Integer.parseInt(e[1]);
                if (slot >= 0) {
                    post(t, g, "kill", cap(who(g, r, slot)) + " killed " + article(monster(e[2])));
                }
                break;
            }
            case "O": {   // a player died
                int victim = Integer.parseInt(e[1]), attacker = Integer.parseInt(e[2]), mod = Integer.parseInt(e[3]);
                String cls = e[4];
                if (attacker >= 0 && attacker != victim) {
                    if (g.mode() == GameServer.Mode.COOP) {
                        post(t, g, "teamkill", cap(who(g, r, attacker)) + " killed " + who(g, r, victim) + " (friendly fire)");
                    } else {
                        String w = weapon(g.game(), mod);
                        post(t, g, "kill", cap(who(g, r, attacker)) + " fragged " + who(g, r, victim) + (w.isEmpty() ? "" : " with the " + w));
                    }
                } else if (cls.startsWith("monster_") || cls.equals("misc_insane") || cls.equals("turret_driver")) {
                    post(t, g, "death", cap(who(g, r, victim)) + " was killed by " + article(monster(cls)));
                } else {
                    post(t, g, "suicide", cap(who(g, r, victim)) + " died (" + cause(g.game(), mod, attacker == victim) + ")");
                }
                break;
            }
            default:
                break;
        }
    }

    private static void post(GameTags t, GameServer g, String type, String text) {
        t.post(new GameTags.Event(g.id(), type, text));
    }

    /** "A player", or a signed-in player's name with names on. */
    private String who(GameServer g, Report r, int slot) {
        GameTags t = tags;
        if (t != null && t.names() && r != null) {
            for (Player p : r.players) {
                if (p.slot == slot) {
                    String n = signedNames.get(g.id() + "/" + p.address);
                    if (n != null) {
                        return n;
                    }
                }
            }
        }
        return "a player";
    }

    private static String cap(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static String article(String name) {
        return ("AEIOU".indexOf(Character.toUpperCase(name.charAt(0))) >= 0 ? "an " : "a ") + name;
    }

    // ---------------------------------------------------------------- names

    private static final Map<String, String> MONSTERS = new HashMap<>();

    static {
        String[][] m = {
                {"monster_berserk", "Berserker"}, {"monster_gladiator", "Gladiator"}, {"monster_gunner", "Gunner"},
                {"monster_infantry", "Enforcer"}, {"monster_soldier_light", "Light Guard"}, {"monster_soldier", "Shotgun Guard"},
                {"monster_soldier_ss", "Machinegun Guard"}, {"monster_tank", "Tank"}, {"monster_tank_commander", "Tank Commander"},
                {"monster_medic", "Medic"}, {"monster_flipper", "Barracuda Shark"}, {"monster_chick", "Iron Maiden"},
                {"monster_parasite", "Parasite"}, {"monster_flyer", "Flyer"}, {"monster_brain", "Brains"},
                {"monster_floater", "Technician"}, {"monster_hover", "Icarus"}, {"monster_mutant", "Mutant"},
                {"monster_supertank", "Super Tank"}, {"monster_boss2", "Hornet"}, {"monster_jorg", "Jorg"},
                {"monster_makron", "Makron"}, {"monster_boss3_stand", "Makron"}, {"misc_insane", "Insane Marine"},
                {"turret_driver", "Turret Driver"},
                // The Reckoning
                {"monster_gekk", "Gekk"}, {"monster_fixbot", "Fixbot"}, {"monster_chick_heat", "Iron Maiden"},
                {"monster_gladb", "Phalanx Gladiator"}, {"monster_soldier_hypergun", "Hyperblaster Guard"},
                {"monster_soldier_lasergun", "Laser Guard"}, {"monster_soldier_ripper", "Ripper Guard"},
                {"monster_boss5", "Super Tank"},
                // Ground Zero
                {"monster_carrier", "Carrier"}, {"monster_widow", "Black Widow"}, {"monster_widow2", "Black Widow"},
                {"monster_stalker", "Stalker"}, {"monster_turret", "Turret"}, {"monster_daedalus", "Daedalus"},
                {"monster_medic_commander", "Medic Commander"}, {"monster_kamikaze", "Kamikaze"},
        };
        for (String[] e : m) {
            MONSTERS.put(e[0], e[1]);
        }
    }

    /** A monster's name as the game's players know it ("monster_infantry" is an Enforcer). */
    static String monster(String cls) {
        String n = MONSTERS.get(cls);
        if (n != null) {
            return n;
        }
        String s = cls.startsWith("monster_") ? cls.substring(8) : cls;
        StringBuilder sb = new StringBuilder();
        for (String w : s.split("_")) {
            if (!w.isEmpty()) {
                sb.append(sb.length() > 0 ? " " : "").append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
            }
        }
        return sb.length() == 0 ? "Monster" : sb.toString();
    }

    /** The weapon of a means of death (the game's MOD_ numbers: the packs number their own from 34). */
    static String weapon(String game, int mod) {
        switch (mod) {
            case 1: return "blaster";
            case 2: return "shotgun";
            case 3: return "super shotgun";
            case 4: return "machinegun";
            case 5: return "chaingun";
            case 6: case 7: return "grenade launcher";
            case 8: case 9: return "rocket launcher";
            case 10: return "hyperblaster";
            case 11: return "railgun";
            case 12: case 13: case 14: return "BFG10K";
            case 15: case 16: case 24: return "hand grenade";
            case 21: return "telefrag";
            default: break;
        }
        if (game.equals("xatrix")) {
            switch (mod) {
                case 34: return "ionripper";
                case 35: return "phalanx";
                case 39: return "trap";
                default: return "";
            }
        }
        if (game.equals("rogue")) {
            switch (mod) {
                case 40: return "chainfist";
                case 41: return "disruptor";
                case 42: return "ETF rifle";
                case 43: return "blaster";
                case 44: return "plasma beam";
                case 45: return "tesla mine";
                case 46: return "prox launcher";
                case 47: return "A-M bomb";
                case 51: return "disruptor";
                default: return "";
            }
        }
        if (game.equals("ctf") && mod == 34) {
            return "grapple";
        }
        return "";
    }

    /** How a player died by their own hand or the level's. */
    static String cause(String game, int mod, boolean self) {
        switch (mod) {
            case 17: return "drowned";
            case 18: return "slime";
            case 19: return "lava";
            case 20: return "crushed";
            case 22: return "fell";
            case 23: return "suicide";
            case 25: case 26: return "blew up";
            case 28: return "found a way out";
            case 30: return "laser";
            case 31: return "the level";
            default: break;
        }
        String w = weapon(game, mod);
        return self && !w.isEmpty() ? "own " + w : "the level";
    }

    // ---------------------------------------------------------------- once a second

    private void tick() {
        try {
            GameTags t = tags;
            Extension x = GatewayHook.extension();
            boolean want = (t != null && t.enabled()) || (x != null && x.wantsReports());
            if (want != on) {
                on = want;
                GameServer.reports(want ? this : null);
                if (!want) {
                    seen.clear();
                }
                logger.info("Quake II: the games' reports {}", want ? "on" : "off");
            }
            GameServers games = module.games();
            List<GameServer> list = games == null ? Collections.emptyList() : games.list();
            Set<String> live = new HashSet<>();
            for (GameServer g : list) {
                if (!g.ended()) {
                    live.add(g.id());
                }
            }
            seen.keySet().retainAll(live);
            signedNames.keySet().removeIf(k -> !live.contains(k.substring(0, k.indexOf('/'))));
            if (t == null) {
                return;
            }
            List<GameTags.Running> running = new ArrayList<>();
            for (GameServer g : list) {
                if (g.ended() || g.mode() == GameServer.Mode.SINGLE) {
                    continue;
                }
                Seen s = seen.get(g.id());
                Report r = s == null ? null : s.last;
                int leader = 0;
                if (r != null) {
                    for (Player p : r.players) {
                        leader = Math.max(leader, p.score);
                    }
                }
                String map = r != null && !r.map.isEmpty() ? r.map : g.map().isEmpty() ? g.startMap() : g.map();
                String mode = g.game().equals("ctf") ? "ctf" : g.mode() == GameServer.Mode.COOP ? "co-op" : "deathmatch";
                int fragLimit = g.mode() == GameServer.Mode.DEATHMATCH ? g.fragLimit() : 0;
                GameTags.Running run = new GameTags.Running(g.id(), map, mode, r != null ? r.players.size() : g.players(),
                        g.maxPlayers(), leader, fragLimit, fragLimit > 0 && leader >= fragLimit);
                if (r != null) {
                    run.levelName = r.levelName;
                    run.levelTime = (int) r.time;
                    run.monstersKilled = r.monstersKilled;
                    run.monstersTotal = r.monstersTotal;
                }
                running.add(run);
            }
            t.flush(running);
        } catch (Throwable e) {   // a scheduled task that throws stops for good
            logger.warn("Quake II: game reports tick failed: {}", e.toString(), e);
        }
    }
}
