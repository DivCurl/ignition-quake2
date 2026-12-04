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

import java.util.ArrayDeque;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Random;

/**
 * Demo build only: a plant in [GameQuake2]DemoPlant/, each device named for what it follows: the
 * Lead Smelter, TIC-101's process ({@link DemoLoop}: the player's fire heats it, the player is the
 * loop's final control element), with its Trigger Valve (TV-101) and Cardio Fan; the Windup Furnace
 * (four zones), heated by the damage the player takes, with its Pain Valve and Cardio Fan; the Blood
 * Bank, the Ammo Vat, the Stride Pump, the Footwork Flow; and the line's state. Its equipment
 * follows the featured player ({@link DemoDrive} says how: this class is only the plant's physics):
 * values ease toward what they're told, the Windup Furnace's Zone 3 is its own wander plus the heat
 * the driver put in ({@code WindupFurnace/Heat}), cooling back to its setpoint, the fans run down
 * over 3 s, and the manual trip ({@link #trip}) ramps the Windup Furnace's Zone 3 past its high
 * limit over 20 s, holds it two minutes and lets it fall back over 30 s. The alarms on these tags are
 * real Ignition alarms (DemoExtension applies them). The line's log ({@code Line/Events}) records
 * each change in plant words. TIC-101's last two minutes are kept as a dataset for the dashboard's
 * trend, so the demo needs no historian. Nothing here reads or writes anything but the module's own
 * provider.
 */
final class DemoPlant {

    static final String DOC = "The demo plant, run by the featured player's game.";
    static final String ABOUT = "The demo plant, run by the featured player's game.";
    static final double SP = 72.0, HI = 76.0, DRILL_PEAK = 78.6;
    static final long RAMP_MS = 20_000, HOLD_MS = 120_000, FALL_MS = 30_000, FAN_RUNDOWN_MS = 3000;
    static final int EVENT_ROWS = 40;
    /** How fast heat leaves the Windup Furnace's Zone 3 (a share of it a second) */
    static final double COOL = 0.05;
    /** The other zones follow Zone 3's rise by these shares (zones 1, 2, 4), around their own bases */
    static final double[] ZONE_SHARE = {0.25, 0.6, 0.5};
    static final double[] ZONE_BASE = {64.8, 69.5, 67.2};
    static final String SMELTER = "Lead Smelter", WINDUP = "Windup Furnace";
    /** The line's states (Line/State): Line/StateText says them in words */
    static final String WAITING = "waiting", STARTING = "starting", RUNNING = "running", IDLE = "idle", TRIPPED = "tripped";

    private final Random random = new Random();
    private ManagedTagProvider provider;
    private final Map<String, Object> written = new HashMap<>();
    /** The line's log, newest first */
    private final ArrayDeque<Object[]> events = new ArrayDeque<>();
    private final DemoLoop loop = new DemoLoop(this::event);
    private long lastTick, fanStopAt;
    private boolean loopWritten;

    // The state: what the plant is now ...
    private double wander = SP - 0.1, windupHeat, zone3 = SP - 0.1;
    private boolean smelterHi, windupHi;
    private double flow, ammo = 65, blood = 100, trigger, pain, fanSpeed;
    private boolean pump, fansOn, bloodLow, wasChanging;
    private String fanState = "stopped";
    private String line = WAITING, lineText = "Waiting for a player", downDetail = "";
    private boolean manDown;
    // ... and what it is told (DemoDrive)
    private double flowTarget, ammoTarget = 65, bloodTarget = 100, triggerTarget, painTarget;
    /** Heat added to the Windup Furnace since the last tick, °C (damage taken) */
    private double heatIn;
    /** The player's fire since the last tick (its shots' damage), and whether they could fire */
    private double damageIn;
    private boolean loopPlayer, loopCanFire, loopChanging;
    private int fragsShipped, manDowns, health = 100;
    private boolean present;
    /** The manual trip: when it started (0: none) and when it was cleared (the fall starts then) */
    private long drillStart, drillFall;
    private double drillFrom;

    /** The tags, made in the provider (every start: the provider keeps no tags of its own). */
    void configure(ManagedTagProvider p) {
        provider = p;
        // The Lead Smelter and its loop
        tag("LeadSmelter/TriggerValve", DataType.Float4);
        fanTags("LeadSmelter");
        tag("TIC101/PV", DataType.Float4);
        tag("TIC101/SP", DataType.Float4);
        tag("TIC101/HiLimit", DataType.Float4);
        tag("TIC101/Band", DataType.Float4);
        tag("TIC101/Out", DataType.Float4);
        tag("TIC101/PidOut", DataType.Float4);
        tag("TIC101/PidRate", DataType.Float4);
        tag("TIC101/Mode", DataType.String);
        tag("TIC101/Windup", DataType.Boolean);
        tag("TIC101/NextStepIn", DataType.Int4);
        tag("TIC101/Iae", DataType.Float4);
        tag("TIC101/IaePid", DataType.Float4);
        tag("TIC101/InTol", DataType.Float4);
        tag("TIC101/InTolPid", DataType.Float4);
        tag("TIC101/History", DataType.DataSet);
        // The Windup Furnace
        for (int z = 1; z <= 4; z++) {
            tag("WindupFurnace/Zone" + z + "/Temp", DataType.Float4);
        }
        tag("WindupFurnace/Zone3/SP", DataType.Float4);
        tag("WindupFurnace/Zone3/HiLimit", DataType.Float4);
        tag("WindupFurnace/Heat", DataType.Float4);
        tag("WindupFurnace/PainValve", DataType.Float4);
        fanTags("WindupFurnace");
        tag("BloodBank/Level", DataType.Float4);
        tag("BloodBank/Low", DataType.Boolean);
        tag("FootworkFlow/Rate", DataType.Float4);
        tag("AmmoVat/Level", DataType.Float4);
        tag("StridePump/Running", DataType.Boolean);
        tag("Line/State", DataType.String);
        tag("Line/StateText", DataType.String);
        tag("Line/ManDown", DataType.Boolean);
        tag("Line/DownDetail", DataType.String);
        tag("Line/Events", DataType.DataSet);
        tag("Kpi/FragsShipped", DataType.Int4);
        tag("Kpi/ManDowns", DataType.Int4);
        for (String d : DemoDrive.DRIVERS.keySet()) {
            tag("Drivers/" + d, DataType.String);
        }
        tag("Trip/Active", DataType.Boolean);
        tag("Trip/Ends", DataType.DateTime);
        tag("_Info/About", DataType.String);
        event("Plant started: waiting for a player");
    }

    private void fanTags(String furnace) {
        tag(furnace + "/CardioFan/Running", DataType.Boolean);
        tag(furnace + "/CardioFan/State", DataType.String);
        tag(furnace + "/CardioFan/Speed", DataType.Float4);
    }

    private void tag(String path, DataType type) {
        provider.configureTag("DemoPlant/" + path, new BasicBoundPropertySet(new PropertyValue(WellKnownTagProps.DataType, type),
                new PropertyValue(WellKnownTagProps.Documentation, DOC)));
    }

    // ---------------------------------------------------------------- what DemoDrive tells it

    /**
     * The line's state (WAITING ... TRIPPED) and its words; a trip's detail ("killed by a Gunner").
     * Each change of the words goes in the line's log ("Line running" for RUNNING).
     */
    synchronized void line(String state, String text, String detail) {
        boolean down = state.equals(TRIPPED);
        manDown = down;
        if (down && detail != null && !detail.isEmpty()) {
            downDetail = detail;
        }
        if (!text.equals(lineText) || !state.equals(line)) {
            if (!(state.equals(RUNNING) && line.equals(RUNNING))) {
                event(state.equals(RUNNING) ? "Line running" : text);
            }
        }
        line = state;
        lineText = text;
    }

    /**
     * The Stride Pump, the Cardio Fans, the Footwork Flow (map units a second), the Trigger Valve
     * (TV-101) and the Pain Valve's opening (%).
     */
    synchronized void equipment(boolean pump, boolean fans, double flow, double trigger, double pain) {
        this.pump = pump;
        this.fansOn = fans;
        this.flowTarget = flow;
        this.triggerTarget = trigger;
        this.painTarget = pain;
    }

    /** The Ammo Vat's level, the Blood Bank's (health, Blood Bank Low below 25). */
    synchronized void levels(double ammo, double blood, boolean present, boolean alive, int health) {
        this.ammoTarget = ammo;
        this.bloodTarget = blood;
        boolean low = present && alive && health < 25;
        if (low && !bloodLow) {
            event(String.format(Locale.ROOT, "Blood Bank low: %d %%", health));
        }
        bloodLow = low;
        this.present = present;
        this.health = health;
    }

    /** Heat added to the Windup Furnace now, in °C (it cools back to its setpoint). */
    synchronized void addHeat(double windup) {
        heatIn += windup;
    }

    /**
     * The Lead Smelter's input, TIC-101's output: the damage of the player's shots since the last
     * call, whether a player is featured, whether they could fire (alive), and whether their
     * weapon is changing (the trigger does nothing: WINDUP).
     */
    synchronized void fire(double damage, boolean player, boolean canFire, boolean changing) {
        damageIn += damage;
        loopPlayer = player;
        loopCanFire = canFire;
        loopChanging = changing;
    }

    synchronized void kpis(int fragsShipped, int manDowns) {
        this.fragsShipped = fragsShipped;
        this.manDowns = manDowns;
    }

    synchronized double ammoLevel() {
        return ammo;
    }

    /** TIC-101's setpoint from the dashboard (DemoLink): the result for the command's log. */
    synchronized String writeSetpoint(double v) {
        String r = loop.writeSp(v, System.currentTimeMillis());
        loopWritten = false;
        return r;
    }

    // ---------------------------------------------------------------- the manual trip

    /** Starts the manual trip (one at a time). False when one is running already. */
    synchronized boolean trip() {
        if (drillStart != 0) {
            return false;
        }
        drillFrom = zone3;
        drillStart = System.currentTimeMillis();
        drillFall = drillStart + RAMP_MS + HOLD_MS;
        return true;
    }

    /** Ends the manual trip early: the value falls back from now. False when none is running. */
    synchronized boolean clear() {
        long now = System.currentTimeMillis();
        if (drillStart == 0 || now >= drillFall) {
            return false;
        }
        drillFall = now;
        return true;
    }

    /** The manual trip's end (the value back at its setpoint), 0 when none runs. */
    synchronized long drillEnds() {
        return drillStart == 0 ? 0 : drillFall + FALL_MS;
    }

    // ---------------------------------------------------------------- the physics, and the tags

    private static double ease(double v, double target, double tau, double dt) {
        return v + (target - v) * Math.min(1.0, dt / tau);
    }

    /** A few times a second: the plant a step on, each tag written when its shown value changed. */
    synchronized void tick() {
        ManagedTagProvider p = provider;
        if (p == null) {
            return;
        }
        long now = System.currentTimeMillis();
        double dt = lastTick == 0 ? 0.2 : Math.max(0.05, Math.min(1.0, (now - lastTick) / 1000.0));
        lastTick = now;
        Date when = new Date(now);
        double n = Math.sqrt(dt);   // noise scaled to the step, so the rate of ticks doesn't change it

        // The Lead Smelter: the player's fire (each shot's damage) into TIC-101's process
        if (loop.step(now, dt, damageIn, loopPlayer, loopCanFire, loopChanging)) {
            loopWritten = false;
        }
        damageIn = 0;
        if (loopPlayer && loopCanFire && loopChanging && !wasChanging) {
            event("TIC-101 windup: weapon change, the trigger does nothing");
        }
        wasChanging = loopPlayer && loopCanFire && loopChanging;
        double pv = loop.pv();
        boolean sHi = smelterHi ? pv > HI - 0.5 : pv > HI;   // the alarm's own deadband
        if (sHi && !smelterHi) {
            event(SMELTER + " overheat (overshoot)");
        }
        smelterHi = sHi;

        // The Windup Furnace: Zone 3 is its wander around the setpoint plus the heat from the damage taken, which cools off
        wander += (SP - 0.1 - wander) * 0.08 * dt + random.nextGaussian() * 0.03 * n;
        windupHeat = Math.min(20, Math.max(0, windupHeat + heatIn - windupHeat * COOL * dt));
        heatIn = 0;
        zone3 = wander + windupHeat;
        // The manual trip drives its Zone 3: up over 20 s, held, then down over 30 s (damage can still push it higher)
        if (drillStart != 0) {
            double target;
            if (now < drillStart + RAMP_MS && now < drillFall) {
                target = drillFrom + (DRILL_PEAK - drillFrom) * ((now - drillStart) / (double) RAMP_MS);
            } else if (now < drillFall) {
                target = DRILL_PEAK + random.nextGaussian() * 0.06;
            } else if (now < drillFall + FALL_MS) {
                double f = (now - drillFall) / (double) FALL_MS;
                target = DRILL_PEAK + (SP - DRILL_PEAK) * f;
            } else {
                target = zone3;
                drillStart = 0;
                drillFall = 0;
            }
            zone3 = Math.max(zone3, target);
        }
        boolean wHi = windupHi ? zone3 > HI - 0.5 : zone3 > HI;
        if (wHi && !windupHi) {
            event("Integral windup: " + WINDUP + " overheat" + (drillStart != 0 ? " (manual trip)" : " (damage taken)"));
        }
        windupHi = wHi;
        // Cardio Fans: running while told to, then a run-down to a stop over 3 s
        if (fansOn) {
            fanState = "running";
            fanStopAt = 0;
        } else if (fanState.equals("running")) {
            fanState = "rundown";
            fanStopAt = now;
        } else if (fanState.equals("rundown") && now - fanStopAt >= FAN_RUNDOWN_MS) {
            fanState = "stopped";
        }
        fanSpeed = fanState.equals("running") ? Math.min(100, fanSpeed + 100 * dt / 1.2)
                : fanState.equals("rundown") ? Math.max(0, Math.min(fanSpeed, 100.0 * (1 - (now - fanStopAt) / (double) FAN_RUNDOWN_MS))) : 0;
        // The valves: TV-101 open while the player fires, the Pain Valve while they're hurt
        trigger = ease(trigger, triggerTarget, 0.5, dt);
        pain = ease(pain, painTarget, 0.5, dt);
        for (String k : new String[] {"LeadSmelter", "WindupFurnace"}) {
            put(k + "/CardioFan/Running", fanState.equals("running"), when);
            put(k + "/CardioFan/State", fanState, when);
            put(k + "/CardioFan/Speed", (float) Math.round(fanSpeed), when);
        }
        put("LeadSmelter/TriggerValve", (float) Math.round(trigger), when);
        double rise = zone3 - SP;
        put("WindupFurnace/Zone1/Temp", (float) round(ZONE_BASE[0] + rise * ZONE_SHARE[0], 1), when);
        put("WindupFurnace/Zone2/Temp", (float) round(ZONE_BASE[1] + rise * ZONE_SHARE[1], 1), when);
        put("WindupFurnace/Zone3/Temp", (float) round(zone3, 1), when);
        put("WindupFurnace/Zone4/Temp", (float) round(ZONE_BASE[2] + rise * ZONE_SHARE[2], 1), when);
        put("WindupFurnace/Zone3/SP", (float) SP, when);
        put("WindupFurnace/Zone3/HiLimit", (float) HI, when);
        put("WindupFurnace/Heat", (float) round(windupHeat, 1), when);
        put("WindupFurnace/PainValve", (float) Math.round(pain), when);
        // TIC-101
        put("TIC101/PV", (float) round(pv, 1), when);
        put("TIC101/SP", (float) loop.sp(), when);
        put("TIC101/HiLimit", (float) DemoLoop.HI, when);
        put("TIC101/Band", (float) DemoLoop.BAND, when);
        put("TIC101/Out", (float) Math.round(loop.out()), when);
        put("TIC101/PidOut", (float) Math.round(loop.pid()), when);
        put("TIC101/PidRate", (float) Math.round(loop.pidRate()), when);
        put("TIC101/Mode", loop.mode(), when);
        put("TIC101/Windup", loop.windup(), when);
        put("TIC101/NextStepIn", (int) loop.nextStepIn(now), when);
        double[] s = loop.scores();
        put("TIC101/Iae", (float) Math.round(s[0]), when);
        put("TIC101/IaePid", (float) Math.round(s[1]), when);
        put("TIC101/InTol", (float) Math.round(s[2]), when);
        put("TIC101/InTolPid", (float) Math.round(s[3]), when);
        if (!loopWritten) {
            p.updateValue("DemoPlant/TIC101/History", loopHistory(), QualityCode.Good, when);
            loopWritten = true;
        }
        // The Footwork Flow, the Ammo Vat, the Blood Bank
        flow = Math.max(0, ease(flow, flowTarget, 1.0, dt));
        ammo = Math.max(0, Math.min(100, ease(ammo, ammoTarget, 0.6, dt)));
        blood = Math.max(0, ease(blood, bloodTarget, 0.6, dt));
        put("FootworkFlow/Rate", (float) (flow < 5 ? 0 : Math.round(flow)), when);
        put("AmmoVat/Level", (float) round(ammo, 1), when);
        put("StridePump/Running", pump, when);
        put("BloodBank/Level", (float) Math.round(blood), when);
        put("BloodBank/Low", bloodLow, when);
        // The line and the tiles
        put("Line/State", line, when);
        put("Line/StateText", lineText, when);
        put("Line/ManDown", manDown, when);
        put("Line/DownDetail", downDetail, when);
        put("Kpi/FragsShipped", present ? fragsShipped : 0, when);
        put("Kpi/ManDowns", present ? manDowns : 0, when);
        for (Map.Entry<String, String> d : DemoDrive.DRIVERS.entrySet()) {
            put("Drivers/" + d.getKey(), d.getValue(), when);
        }
        put("Trip/Active", drillStart != 0, when);
        put("Trip/Ends", drillStart == 0 ? null : new Date(drillEnds()), when);
        put("_Info/About", ABOUT, when);
    }

    // ---------------------------------------------------------------- the line's log

    private void event(String text) {
        synchronized (events) {
            events.addFirst(new Object[] {new Date(), text});
            while (events.size() > EVENT_ROWS) {
                events.removeLast();
            }
        }
        if (provider == null) {
            return;
        }
        int rows = events.size(), i = 0;
        Object[] t = new Object[rows], x = new Object[rows];
        synchronized (events) {
            for (Object[] r : events) {
                t[i] = r[0];
                x[i] = r[1];
                i++;
            }
        }
        provider.updateValue("DemoPlant/Line/Events", new BasicDataset(new String[] {"Time", "Text"},
                new Class<?>[] {Date.class, String.class}, new Object[][] {t, x}), QualityCode.Good, new Date());
    }

    /** TIC-101's last two minutes, a row a second: PV, SP, the band's bottom and width, OUT (to 100). */
    private BasicDataset loopHistory() {
        ArrayDeque<Object[]> rows = loop.history();
        int n = rows.size();
        Object[][] cols = new Object[6][n];
        int i = 0;
        for (Object[] r : rows) {
            for (int c = 0; c < 6; c++) {
                cols[c][i] = r[c];
            }
            i++;
        }
        return new BasicDataset(new String[] {"t_stamp", "PV", "SP", "BandLo", "BandW", "OUT"},
                new Class<?>[] {Date.class, Double.class, Double.class, Double.class, Double.class, Double.class}, cols);
    }

    private void put(String path, Object value, Date when) {
        if (written.containsKey(path) && Objects.equals(written.get(path), value)) {
            return;
        }
        provider.updateValue("DemoPlant/" + path, value, QualityCode.Good, when);
        written.put(path, value);
    }

    private static double round(double v, int places) {
        double f = Math.pow(10, places);
        return Math.round(v * f) / f;
    }

    /**
     * For the play page's mirror: TIC-101 as its faceplate shows it (PV, SP, the band and the High
     * limit, OUT, the PID's figure, WINDUP, the scores), the Windup Furnace's Zone 3 and its heat
     * from damage taken, the manual trip, and the line's state (a trip says how, never by whom by
     * name).
     */
    synchronized String mirrorJson() {
        long now = System.currentTimeMillis();
        double[] s = loop.scores();
        long ends = drillEnds();
        return String.format(Locale.ROOT, "{\"tag\":\"[GameQuake2]DemoPlant/TIC101/PV\",\"loop\":\"TIC-101\",\"name\":%s,\"mode\":%s,"
                        + "\"pv\":%.1f,\"sp\":%.1f,\"hi\":%.1f,\"band\":%.1f,\"out\":%.0f,\"pid\":%.0f,\"pidRate\":%.0f,\"windup\":%b,"
                        + "\"iae\":%.0f,\"iaePid\":%.0f,\"inTol\":%.0f,\"inTolPid\":%.0f,\"nextStepIn\":%d,"
                        + "\"windupZ3\":%.1f,\"windupHeat\":%.1f,\"trip\":%b,\"tripEndsInS\":%d,\"state\":%s,\"line\":%s,\"manDown\":%b,\"lastTrip\":%s}",
                Json.string(SMELTER), Json.string(loop.mode()), loop.pv(), loop.sp(), DemoLoop.HI, DemoLoop.BAND, loop.out(), loop.pid(),
                loop.pidRate(), loop.windup(), s[0], s[1], s[2], s[3], loop.nextStepIn(now), zone3, windupHeat, drillStart != 0,
                ends == 0 ? 0 : Math.max(0, (ends - now) / 1000), Json.string(line), Json.string(lineText), manDown, Json.string(downDetail));
    }
}
