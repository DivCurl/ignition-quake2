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

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Demo build only: how the featured player runs the demo plant. Every binding between the game and
 * the plant is here and nowhere else, with the words the dashboard's tooltips show ({@link
 * #DRIVERS}, written to DemoPlant/Drivers/): change a mapping in this class and the plant and its
 * tooltips follow. {@link DemoPlant} is only the plant's physics. Each device is named for what it
 * follows:
 * <ul>
 * <li>Stride Pump: runs while the player moves; stops at once when they stop.</li>
 * <li>Cardio Fans: start with the pump and spin; run down 3 s after the player stops.</li>
 * <li>Footwork Flow: the player's speed, in map units a second (running is 300).</li>
 * <li>Ammo Vat: the ammo left for the weapon in hand, of what the player can carry (the blaster needs none: full).</li>
 * <li>Blood Bank: health, in percent (Blood Bank Low below 25).</li>
 * <li>Lead Smelter: TIC-101's process ({@link DemoLoop}), with the player as the loop's final control element: each
 *     shot heats it by the weapon's damage ({@link #DAMAGE}: the railgun, rockets and the BFG far more than the blaster
 *     or the machinegun), so the rate of fire is the loop's output. Quake II has no reload, so a weapon change is the
 *     actuator's saturation: for about a second after the weapon in hand changes (by choice, or the game's own change
 *     when it runs dry), and while it's empty, the trigger does nothing and WINDUP lights.</li>
 * <li>Windup Furnace: integrates the damage the player takes, and cools back.</li>
 * <li>Trigger Valve (TV-101): open while the player fires. Pain Valve: open while they're hurt.</li>
 * <li>The line: the player's death trips it (Man Down until the respawn); a respawn or a new level is a start-up
 *     (pump, then fans after 2 s, then the furnaces); a deathmatch's frag limit idles the line until the next map
 *     (Quake II has no rounds). A level restarted (the level's clock going back) is a new level, never a death.
 *     Nobody featured: "Waiting for a player".</li>
 * <li>Tiles: TIC-101's scores (DemoLoop), Frags Shipped (kills), Man Downs (deaths). Quake II's server doesn't count
 *     hits, so no accuracy tiles.</li>
 * </ul>
 */
final class DemoDrive {

    /** What each part follows, as the dashboard's tooltips say it after the reading (DemoPlant/Drivers/NAME) */
    static final Map<String, String> DRIVERS = new LinkedHashMap<>();

    static {
        DRIVERS.put("StridePump", "runs while the player moves");
        DRIVERS.put("CardioFans", "run while the player moves");
        DRIVERS.put("FootworkFlow", "the speed of the player, in map units a second");
        DRIVERS.put("AmmoVat", "the ammo for the weapon in hand");
        DRIVERS.put("BloodBank", "the health of the player");
        DRIVERS.put("WindupFurnace", "Damage taken, integrated. Mind the windup.");
        DRIVERS.put("LeadSmelter", "heated by each shot the player fires, by its damage");
        DRIVERS.put("TriggerValve", "opens while the player fires");
        DRIVERS.put("PainValve", "opens while the player takes damage");
        DRIVERS.put("TIC101Out", "The player's rate of fire, weighted by each shot's damage: 100 % is 160 damage a second");
        DRIVERS.put("TIC101Windup", "Lit while the player changes weapons: the output is stuck at 0 while the controller asks for more");
        DRIVERS.put("Line", "A death trips the line until the respawn");
        DRIVERS.put("FragsShipped", "Kills");
        DRIVERS.put("ManDowns", "Deaths");
    }

    /**
     * Damage of one unit of ammo, by weapon (Quake II's single-player values; the shotguns' pellets
     * added up, the Super Shotgun's two shells a shot, the BFG's 50 cells a shot). The blaster uses
     * none: {@link #BLASTER} a shot, about two a second while held.
     */
    static final Map<String, Double> DAMAGE = new HashMap<>();
    static final double BLASTER = 10, BLASTER_SHOTS_PER_S = 2, OTHER = 20;

    static {
        DAMAGE.put("Shotgun", 48.0);
        DAMAGE.put("Super Shotgun", 60.0);
        DAMAGE.put("Machinegun", 8.0);
        DAMAGE.put("Chaingun", 6.0);
        DAMAGE.put("Grenade Launcher", 120.0);
        DAMAGE.put("Grenades", 125.0);
        DAMAGE.put("Rocket Launcher", 120.0);
        DAMAGE.put("HyperBlaster", 20.0);
        DAMAGE.put("Railgun", 150.0);
        DAMAGE.put("BFG10K", 10.0);
        // The mission packs
        DAMAGE.put("Ionripper", 25.0);
        DAMAGE.put("Phalanx", 70.0);
        DAMAGE.put("ETF Rifle", 10.0);
        DAMAGE.put("Plasma Beam", 15.0);
        DAMAGE.put("Prox Launcher", 90.0);
    }

    /**
     * The most ammo a weapon can use between two reports (0.2 s, with some jitter): more than this
     * at once isn't shots (a "give" at the console, a level's own change) and heats nothing.
     */
    static final Map<String, Integer> MAX_USE = new HashMap<>();
    static final int MAX_USE_OTHER = 6;

    static {
        MAX_USE.put("Shotgun", 2);
        MAX_USE.put("Super Shotgun", 4);
        MAX_USE.put("Machinegun", 6);
        MAX_USE.put("Chaingun", 12);
        MAX_USE.put("Grenade Launcher", 2);
        MAX_USE.put("Grenades", 2);
        MAX_USE.put("Rocket Launcher", 2);
        MAX_USE.put("HyperBlaster", 6);
        MAX_USE.put("Railgun", 2);
        MAX_USE.put("BFG10K", 50);
        MAX_USE.put("Ionripper", 6);
        MAX_USE.put("Phalanx", 2);
        MAX_USE.put("ETF Rifle", 6);
        MAX_USE.put("Plasma Beam", 6);
        MAX_USE.put("Prox Launcher", 2);
    }

    /** Moving: faster than this (map units a second; walking is about 150, running 300) */
    static final double MOVING = 20;
    static final double FULL_SPEED = 300;
    static final long FANS_AFTER_MS = 2000, FURNACES_AFTER_MS = 4000, RUNNING_AFTER_MS = 6000;
    /** The Windup Furnace's rise for each point of damage taken, in °C */
    static final double HURT_HEAT = 0.06;
    /** A weapon change: the trigger does nothing for this long after the weapon in hand changes (the new one coming up) */
    static final long CHANGE_MS = 900;
    /** The Pain Valve stays open this long after a hit */
    static final long HURT_OPEN_MS = 700;

    private long startup, lastAt, changeAt, hurtAt;
    private boolean wasAlive, aliveSeen, wasFeatured, roundOver;
    private String map = "", weapon = "";
    private double levelTime;
    private int lastHealth = -1, lastAmmo = -1, kills0, deaths0;
    private double speedSmooth, blasterCarry;

    /** 5 times a second: the featured player's snapshot onto the plant. */
    void drive(DemoFeatured.Snapshot s, DemoPlant plant, long now) {
        double dt = lastAt == 0 ? 0.2 : Math.min(1.0, (now - lastAt) / 1000.0);
        lastAt = now;
        if (!s.featured || !s.inLevel) {
            if (wasFeatured) {
                reset();
            }
            plant.line(DemoPlant.WAITING, "Waiting for a player", "");
            stop(plant);
            plant.levels(plant.ammoLevel(), 100, false, false, 100);
            plant.fire(0, false, false, false);
            plant.kpis(0, 0);
            return;
        }
        if (!wasFeatured) {   // a player to follow: their kills and deaths count from here
            wasFeatured = true;
            kills0 = s.kills;
            deaths0 = s.deaths;
        }
        // A new level (or the first), or the level restarted (its clock went back): a start-up, never a death
        boolean restarted = s.levelTime < levelTime - 1;
        levelTime = s.levelTime;
        if (!s.map.equals(map) || restarted) {
            map = s.map;
            startup = now;
            roundOver = false;
            lastHealth = s.health;
            lastAmmo = s.ammo;
            wasAlive = s.alive;
            aliveSeen = s.alive;
            weapon = s.weapon;
            changeAt = 0;
        }
        // Shots and their damage: ammo used (by the weapon's damage), or the blaster held
        double damageFired = 0;
        if (s.alive) {
            // (the same weapon as last time: a change shows another weapon's ammo, not shots; and no
            // more than the weapon can fire in a report's time)
            if (!s.noAmmo && s.weapon.equals(weapon) && lastAmmo >= 0 && s.ammo < lastAmmo
                    && lastAmmo - s.ammo <= MAX_USE.getOrDefault(s.weapon, MAX_USE_OTHER)) {
                damageFired = (lastAmmo - s.ammo) * DAMAGE.getOrDefault(s.weapon, OTHER);
            } else if (s.noAmmo && s.firing) {
                blasterCarry += BLASTER_SHOTS_PER_S * dt;
                double fired = Math.floor(blasterCarry);
                blasterCarry -= fired;
                damageFired = fired * BLASTER;
            }
        }
        int hurt = s.alive && lastHealth > 0 && s.health < lastHealth ? lastHealth - s.health : 0;
        if (hurt > 0) {
            hurtAt = now;
        }
        lastAmmo = s.ammo;
        lastHealth = s.health;
        int frags = s.kills - kills0, downs = s.deaths - deaths0;
        double ammo = s.noAmmo ? 100 : Math.max(0, Math.min(100, s.ammo * 100.0 / Math.max(1, s.ammoMax)));
        // A weapon change while alive (not a respawn's new blaster): the trigger does nothing for a moment
        if (s.alive && wasAlive && !s.weapon.equals(weapon)) {
            changeAt = now;
        }
        weapon = s.weapon;
        boolean changing = s.alive && (now - changeAt < CHANGE_MS || !s.noAmmo && s.ammo <= 0);

        if (!s.alive) {
            wasAlive = false;
            plant.fire(0, true, false, false);
            if (!aliveSeen) {   // not in the game yet this level (it's loading): no death to trip on
                plant.line(DemoPlant.STARTING, "Starting up", "");
                stop(plant);
                plant.kpis(Math.max(0, frags), Math.max(0, downs));
                return;
            }
            // man down: the line trips until the respawn
            plant.line(DemoPlant.TRIPPED, "Line tripped: man down" + (s.lastDeath.isEmpty() ? "" : " (" + s.lastDeath + ")"), s.lastDeath);
            stop(plant);
            plant.levels(plant.ammoLevel(), 0, true, false, 0);
            plant.kpis(Math.max(0, frags), Math.max(0, downs));
            return;
        }
        aliveSeen = true;
        if (!wasAlive) {   // respawned: a start-up
            wasAlive = true;
            startup = now;
        }
        plant.fire(damageFired, true, true, changing);
        roundOver |= s.roundOver;
        plant.levels(ammo, Math.max(0, s.health), true, true, s.health);
        if (roundOver) {   // the frag limit: idle until the next map
            plant.line(DemoPlant.IDLE, "Idle: frag limit reached", "");
            stop(plant);
            plant.kpis(Math.max(0, frags), Math.max(0, downs));
            return;
        }
        long t = now - startup;
        boolean moving = s.speed > MOVING;
        boolean starting = t < RUNNING_AFTER_MS;
        plant.line(starting ? DemoPlant.STARTING : DemoPlant.RUNNING, !starting ? "Running"
                : t < FANS_AFTER_MS ? "Starting up: Stride Pump" : t < FURNACES_AFTER_MS ? "Starting up: Cardio Fans" : "Starting up: furnaces firing", "");
        boolean pump = moving || starting;
        boolean fans = moving && !starting || starting && t >= FANS_AFTER_MS;
        speedSmooth += (Math.min(s.speed, FULL_SPEED * 1.2) - speedSmooth) * Math.min(1, dt * 2.5);
        plant.equipment(pump, fans, speedSmooth, s.firing && !changing ? 100 : 0, now - hurtAt < HURT_OPEN_MS ? 100 : 0);
        if (t >= FURNACES_AFTER_MS) {
            plant.addHeat(hurt * HURT_HEAT);
        }
        plant.kpis(Math.max(0, frags), Math.max(0, downs));
    }

    /** Everything stopped (death, idle, nobody featured): the fans run down on their own. */
    private void stop(DemoPlant plant) {
        plant.equipment(false, false, 0, 0, 0);
        speedSmooth = 0;
    }

    private void reset() {
        wasFeatured = false;
        map = "";
        weapon = "";
        levelTime = 0;
        lastHealth = lastAmmo = -1;
        wasAlive = aliveSeen = false;
        roundOver = false;
        speedSmooth = 0;
        blasterCarry = 0;
        changeAt = hurtAt = 0;
    }
}
