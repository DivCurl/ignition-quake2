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

import java.util.List;
import java.util.Locale;

/**
 * HTML for the start page and the Controls Help page, in ignition-quake's and ignition-doom's
 * layout and style (dark theme, Courier New, header, stats bar, cards, tables, footer); only the
 * game's name, emblem and accent color differ. The play page is the browser client's own page
 * (client/web/shell.html), in the same style.
 */
final class Pages {

    private Pages() {
    }

    /** Quake II's accent (titles, borders, buttons): olive. Links stay amber, as in the other modules. */
    static final String ACCENT = "#8a9a3a";

    private static final String[] SKILLS = {"Easy", "Medium", "Hard", "Hard+"};

    static final String STYLE = (""
            + "* { box-sizing: border-box; margin: 0; padding: 0; }\n"
            + "body { background: #0d0d0d; color: #c8c8c8; font-family: 'Courier New', monospace; }\n"
            + ".page { padding: 24px; }\n"
            // Single Player and Multiplayer side by side (one column when narrow); Games full width below
            + ".cards { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 18px; align-items: stretch; margin-bottom: 18px; }\n"
            + ".cards .card { margin-bottom: 0; }\n"
            + "@media (max-width: 1000px) { .cards { grid-template-columns: minmax(0, 1fr); } }\n"
            + ".player-bar { display: flex; flex-wrap: wrap; align-items: flex-end; gap: 14px 18px; }\n"
            + ".player-bar .field { width: 200px; }\n"
            // The player: Anonymous or signed in, with Sign In or Sign Out, and a line on the saves
            + ".player-bar .field.wide { width: 260px; }\n"
            + ".acct { display: flex; align-items: center; justify-content: space-between; gap: 10px; background: #0d0d0d; border: 1px solid #383838; padding: 0 3px 0 10px; font-size: 13px; height: 31px; box-sizing: border-box; }\n"
            + ".acct .who { color: #c8c8c8; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }\n"
            + ".acct .who.signed { color: #b9c96a; font-weight: bold; }\n"
            + ".acct .d-small-btn { padding: 3px 10px; }\n"
            + ".bar-note { flex-basis: 100%; margin-top: -4px; }\n"
            + ".bar-note b { color: #c8c8c8; font-weight: normal; }\n"
            + ".muted.anon-warn { color: #ff8844; margin-top: 8px; }\n"
            // The Saves card: a signed-in player's saves, newest first, to load or delete
            + ".saves { display: grid; grid-template-columns: repeat(auto-fill, minmax(330px, 1fr)); gap: 14px; }\n"
            + ".save { display: flex; justify-content: space-between; align-items: center; gap: 14px; background: #0d0d0d; border: 1px solid #2f361a; padding: 12px 14px; }\n"
            + ".save-name { color: #e0e0e0; font-weight: bold; font-size: 13px; }\n"
            + ".save-level { color: #b9c96a; font-size: 13px; margin-top: 4px; }\n"
            + ".save-game { color: #8a8a8a; font-size: 11px; margin-top: 2px; letter-spacing: 1px; text-transform: uppercase; }\n"
            + ".save-when { color: #8a8a8a; font-size: 11px; margin-top: 4px; }\n"
            + ".save-actions { display: flex; flex-direction: column; gap: 8px; flex: none; }\n"
            + ".save-actions .btn { width: auto; margin: 0; padding: 7px 16px; font-size: 11px; }\n"
            + ".save-actions .d-small-btn { text-align: center; }\n"
            + ".save-actions .d-small-btn.confirm { border-color: #ff6b6b; color: #ff6b6b; }\n"
            + ".saves-note { margin-top: 12px; }\n"
            + ".saves-note b { color: #c8c8c8; font-weight: normal; }\n"
            + ".bar-title { color: ACCENT; font-size: 13px; font-weight: bold; text-transform: uppercase; letter-spacing: 3px; align-self: center; margin-right: 6px; }\n"
            + ".footer { border-top: 1px solid #1a1a1a; padding-top: 14px; margin-top: 8px; }\n"
            + ".footer-note { color: #808080; font-size: 11px; letter-spacing: 1px; }\n"
            + ".footer-note a { color: #9a9a9a; }\n"
            + ".footer-note a:hover { color: #ddd; }\n"
            + ".footer-notice { color: #6e6e6e; font-size: 11px; margin-top: 6px; }\n"
            + ".btn-row { display: flex; gap: 12px; }\n"
            + ".btn-row .btn { flex: 1; }\n"
            + ".btn-alt { background: #1a1a1a; color: #ddd; border-color: #555; }\n"
            + ".btn-alt:hover { background: #333; border-color: ACCENT; }\n"
            + ".header { border-bottom: 1px solid #333; padding-bottom: 14px; margin-bottom: 8px; }\n"
            + ".header-row { display: flex; align-items: center; gap: 18px; }\n"
            + ".header-logo { height: 110px; width: auto; border-radius: 3px; }\n"
            + ".header-text { display: flex; flex-direction: column; gap: 6px; }\n"
            + ".header-title { color: ACCENT; font-size: 28px; font-weight: bold; text-transform: uppercase; letter-spacing: 6px; }\n"
            + ".header-desc { color: #b4b4b4; font-size: 13px; letter-spacing: 3px; text-transform: uppercase; }\n"
            + ".header-credit { color: #8c8c8c; font-size: 12px; letter-spacing: 1px; }\n"
            + ".header-credit a { color: #e8a33d; font-weight: bold; }\n"
            + ".stats-bar { display: flex; align-items: center; flex-wrap: wrap; color: #999; font-size: 12px; margin: 10px 0 22px 0; }\n"
            + ".stats-bar .sep { margin: 0 10px; color: #444; }\n"
            + ".stat-ver { color: #9a9a9a; }\n"
            + ".stat-links { margin-left: auto; display: flex; gap: 14px; }\n"
            + ".stat-link { color: #e8a33d; font-size: 12px; text-decoration: none; letter-spacing: 1px; text-transform: uppercase; }\n"
            + ".stat-link:hover { color: #ffc266; text-decoration: underline; }\n"
            + ".ok { color: #9fbf5a; }\n"
            + ".warn { background: #1a0a00; border: 1px solid #663300; color: #ff8844; padding: 9px 16px; font-size: 12px; margin-bottom: 18px; letter-spacing: 1px; }\n"
            + ".card { background: #111; border: 1px solid #2a2a2a; padding: 20px 22px; margin-bottom: 18px; }\n"
            + ".card-title { color: ACCENT; font-size: 13px; font-weight: bold; text-transform: uppercase; letter-spacing: 3px; margin-bottom: 16px; padding-bottom: 10px; border-bottom: 1px solid #2a2a2a; }\n"
            + ".fields { display: grid; grid-template-columns: repeat(auto-fit, minmax(180px, 1fr)); gap: 14px; }\n"
            + ".field label { display: block; color: #aaa; font-size: 12px; text-transform: uppercase; letter-spacing: 2px; margin-bottom: 6px; }\n"
            + "select, input[type=text] { background: #0d0d0d; border: 1px solid #383838; color: #c8c8c8; font-family: inherit; font-size: 13px; padding: 7px 10px; width: 100%; outline: none; }\n"
            + "select:focus, input[type=text]:focus { border-color: ACCENT; }\n"
            + ".btn { display: block; width: 100%; background: #2c3311; color: #e6eec4; border: 1px solid ACCENT; font-family: inherit; font-size: 12px; font-weight: bold; text-transform: uppercase; letter-spacing: 3px; padding: 10px 0; cursor: pointer; margin-top: 18px; }\n"
            + ".btn:hover { background: ACCENT; color: #fff; }\n"
            + ".btn:disabled { opacity: .5; cursor: default; }\n"
            + ".btn:disabled:hover { background: #2c3311; color: #e6eec4; }\n"
            + ".btn-alt:disabled:hover { background: #1a1a1a; color: #ddd; }\n"
            + ".error { color: #ff6b6b; font-size: 12px; margin-top: 10px; min-height: 14px; }\n"
            + "table { width: 100%; border-collapse: collapse; font-size: 12px; }\n"
            + ".table-wrap { overflow-x: auto; }\n"
            + "td.nowrap { white-space: nowrap; }\n"
            + "th, td { text-align: left; padding: 6px 8px; border-bottom: 1px solid #222; }\n"
            + "th { color: #888; text-transform: uppercase; letter-spacing: 1px; font-weight: normal; }\n"
            + "a { color: #e8a33d; text-decoration: none; }\n"
            + "a:hover { text-decoration: underline; }\n"
            + ".muted { color: #8a8a8a; font-size: 12px; line-height: 1.5; }\n"
            + ".end-btn { background: #2a1405; color: #ffd0a8; border: 1px solid #7a4318; font-family: inherit; font-size: 10px; letter-spacing: 1px; text-transform: uppercase; padding: 3px 9px; margin-left: 8px; cursor: pointer; }\n"
            + ".end-btn:hover { background: #7a4318; color: #fff; }\n").replace("ACCENT", ACCENT);

    /**
     * The play password prompt and the Admin Settings dialog (drawn by static/admin.js), in
     * ignition-quake's style with Quake II's accent.
     */
    static final String DIALOG_STYLE = (""
            + "input[type=password], input[type=number] { background: #0d0d0d; border: 1px solid #383838; color: #c8c8c8; font-family: inherit; font-size: 13px; padding: 7px 10px; width: 100%; outline: none; }\n"
            + "input[type=password]:focus, input[type=number]:focus { border-color: ACCENT; }\n"
            + ".dialog { display: none; position: fixed; inset: 0; background: rgba(0,0,0,.92); z-index: 100; align-items: center; justify-content: center; overflow-y: auto; padding: 24px 0; }\n"
            + ".dialog.visible { display: flex; }\n"
            + ".dialog-box { background: #111; border: 1px solid #4a5420; padding: 30px 34px; width: 100%; max-width: 480px; margin: auto; }\n"
            + ".dialog-box.small { max-width: 360px; text-align: center; }\n"
            + ".d-title { color: ACCENT; font-size: 14px; font-weight: bold; text-transform: uppercase; letter-spacing: 4px; text-align: center; margin-bottom: 14px; }\n"
            + ".d-text { color: #b4b4b4; font-size: 12px; line-height: 1.5; margin-bottom: 16px; }\n"
            + ".d-section { color: ACCENT; font-size: 12px; font-weight: bold; text-transform: uppercase; letter-spacing: 3px; margin: 22px 0 10px; padding-bottom: 6px; border-bottom: 1px solid #2a2a2a; }\n"
            + ".d-field { margin-bottom: 12px; }\n"
            + ".d-field label { display: block; color: #aaa; font-size: 12px; text-transform: uppercase; letter-spacing: 2px; margin-bottom: 6px; }\n"
            + ".d-hint { color: #8c8c8c; font-size: 11px; line-height: 1.5; margin-top: 5px; }\n"
            + ".d-msg { color: #ff6b6b; font-size: 12px; min-height: 16px; margin: 10px 0 4px; line-height: 1.4; }\n"
            + ".d-msg.ok { color: #9fbf5a; }\n"
            + ".d-row { display: flex; gap: 8px; }\n"
            + ".d-row input { flex: 1; letter-spacing: 1px; }\n"
            + ".d-actions { display: flex; align-items: center; gap: 18px; }\n"
            + ".d-actions .btn { width: auto; padding: 10px 22px; margin-top: 6px; }\n"
            + ".d-link { background: none; border: none; color: #9a9a9a; font-family: inherit; font-size: 12px; letter-spacing: 1px; text-transform: uppercase; cursor: pointer; padding: 6px 0; }\n"
            + ".d-link:hover { color: #ddd; text-decoration: underline; }\n"
            + ".d-link.block { display: block; margin: 14px auto 0; }\n"
            + ".d-small-btn { background: #1a1a1a; color: #ddd; border: 1px solid #444; font-family: inherit; font-size: 11px; letter-spacing: 1px; text-transform: uppercase; padding: 6px 12px; cursor: pointer; white-space: nowrap; }\n"
            + ".d-small-btn:hover { border-color: ACCENT; color: #fff; }\n"
            + ".d-footer { display: flex; justify-content: space-between; margin-top: 24px; padding-top: 10px; border-top: 1px solid #2a2a2a; }\n"
            + ".d-check { display: flex; align-items: flex-start; gap: 8px; font-size: 12px; color: #b4b4b4; line-height: 1.5; margin: 4px 0 12px; }\n"
            + ".d-check input { margin-top: 3px; }\n"
            + ".d-who { color: #b9c96a; }\n"
            + ".check { display: flex; align-items: center; gap: 8px; font-size: 13px; }\n"
            // Optional logos under the header (user-lib/quake2/branding/), faded so they stay in the background
            + ".branding-row { display: flex; align-items: center; gap: 32px; margin-top: 10px; padding-top: 10px; border-top: 1px solid #1e1e1e; }\n"
            + ".branding-logo { height: 26px; width: auto; opacity: 0.55; }\n"
            + "input[type=number] { margin: 0; }\n"
            + ".join-btn, .link-btn { background: #2c3311; color: #e6eec4; border: 1px solid ACCENT; font-family: inherit; font-size: 10px; letter-spacing: 1px; text-transform: uppercase; padding: 3px 9px; margin-left: 8px; cursor: pointer; }\n"
            + ".link-btn { background: #1a1a1a; color: #ccc; border-color: #444; }\n"
            + ".join-btn:hover { background: ACCENT; color: #fff; }\n"
            + ".link-btn:hover { border-color: ACCENT; color: #fff; }\n"
            + ".join-btn:disabled { opacity: .5; cursor: default; }\n"
            + "tr.picked td { background: #1e2410; }\n").replace("ACCENT", ACCENT);

    /**
     * The start page. browser: this browser's id (its games can be opened and ended from here);
     * admin: the gateway admin is logged in (any game can be ended); me: the signed-in player, or
     * null (anonymous).
     */
    static String start(Quake2Module m, String browser, boolean admin, Players.Info me) {
        StringBuilder sb = new StringBuilder(8192);
        sb.append("<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"UTF-8\">")
          .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
          .append("<title>Ignition Quake II</title><style>").append(STYLE).append(DIALOG_STYLE).append("</style></head><body>")
          // The play password prompt, shown when a game is started and the password is needed
          .append("<div class=\"dialog\" id=\"playDialog\"><div class=\"dialog-box small\">")
          .append("<div class=\"d-title\">Password Required</div>")
          .append("<div class=\"d-text\">Enter the play password to start a game.</div>")
          .append("<input type=\"password\" id=\"playPw\" autocomplete=\"off\" placeholder=\"Play password\">")
          .append("<div class=\"d-actions\" style=\"justify-content:center\"><button class=\"btn\" id=\"playOk\">Enter</button></div>")
          .append("<div class=\"d-msg\" id=\"playMsg\"></div>")
          .append("<button class=\"d-link block\" id=\"playCancel\">Cancel</button>")
          .append("<button class=\"d-link block\" id=\"playAdmin\">Gateway admin? Open Admin Settings</button>")
          .append("</div></div>")
          // Sign In (static/start.js): a name and password, then New Player for a pair not seen before
          .append("<div class=\"dialog\" id=\"signDialog\"><div class=\"dialog-box\">")
          .append("<div id=\"signForm\"><div class=\"d-title\">Sign In</div>")
          .append("<div class=\"d-text\">Sign in to keep your saves on the gateway and play them from any browser. ")
          .append("A name and password you haven't used before make a new player.</div>")
          .append("<div class=\"d-field\"><label for=\"signName\">Name</label><input type=\"text\" id=\"signName\" maxlength=\"15\" ")
          .append("autocomplete=\"username\" spellcheck=\"false\" placeholder=\"Shown in the game\"></div>")
          .append("<div class=\"d-field\"><label for=\"signPw\">Password</label><input type=\"password\" id=\"signPw\" maxlength=\"128\" ")
          .append("autocomplete=\"current-password\">")
          .append("<div class=\"d-hint\">At least 6 characters. Use one just for this gateway: it guards your saves, ")
          .append("and can't be recovered (a forgotten password means a new player).</div></div>")
          .append("<div class=\"d-msg\" id=\"signMsg\"></div>")
          .append("<div class=\"d-actions\"><button class=\"btn\" id=\"signOk\">Sign In</button>")
          .append("<button class=\"d-link\" id=\"signCancel\">Cancel</button></div></div>")
          .append("<div id=\"signNew\" style=\"display:none\"><div class=\"d-title\">New Player</div>")
          .append("<div class=\"d-text\">No player named <span class=\"d-who\" id=\"signNewName\"></span> has that password on this gateway yet.</div>")
          .append("<div class=\"d-text\">If you've played as <span id=\"signNewName2\"></span> before, go back and check the password: ")
          .append("a different password makes a different player, with no saves.</div>")
          .append("<label class=\"d-check\" id=\"signKeepRow\" style=\"display:none\"><input type=\"checkbox\" id=\"signKeep\" checked> ")
          .append("<span id=\"signKeepText\"></span></label>")
          .append("<div class=\"d-msg\" id=\"signNewMsg\"></div>")
          .append("<div class=\"d-actions\"><button class=\"btn\" id=\"signCreate\">Create Player</button>")
          .append("<button class=\"d-link\" id=\"signBack\">Back</button></div></div>")
          .append("</div></div>")
          // A name for a match (static/start.js): asked of an anonymous player joining from a
          // shared link, or joining or hosting with Name in Matches empty
          .append("<div class=\"dialog\" id=\"nameDialog\"><div class=\"dialog-box small\">")
          .append("<div class=\"d-title\" id=\"nameTitle\">Join Match</div>")
          .append("<div class=\"d-text\">Choose the name the other players will see.</div>")
          .append("<input type=\"text\" id=\"nameAsk\" maxlength=\"15\" autocomplete=\"off\" spellcheck=\"false\" placeholder=\"Your name\">")
          .append("<div class=\"d-msg\" id=\"nameMsg\"></div>")
          .append("<div class=\"d-actions\" style=\"justify-content:center\"><button class=\"btn\" id=\"nameOk\">Join</button></div>")
          .append("<button class=\"d-link block\" id=\"nameSignIn\">Sign in instead</button>")
          .append("<button class=\"d-link block\" id=\"nameCancel\">Cancel</button>")
          .append("</div></div>")
          .append("<div class=\"dialog\" id=\"adminDialog\"><div class=\"dialog-box\" id=\"adminBox\"></div></div>")
          .append("<div class=\"page\">")
          .append(header(m));

        if (m == null) {
            sb.append("<div class=\"warn\" style=\"margin-top:20px\">The Quake II module is not running. Check the gateway log.</div>");
            return sb.append("</div></body></html>").toString();
        }

        String status = m.status();
        boolean ready = "ready".equals(status);
        GameServers games = m.games();
        List<GameServer> all = games != null ? games.list() : List.of();
        List<GameServer> list = new java.util.ArrayList<>(), matches = new java.util.ArrayList<>();
        for (GameServer g : all) {
            (g.mode() == GameServer.Mode.SINGLE ? list : matches).add(g);
        }
        long up = m.uptimeSeconds();
        sb.append("<div class=\"stats-bar\"><span>Games: ").append(all.size()).append(" / ").append(m.maxGames()).append("</span>")
          .append("<span class=\"sep\">|</span><span id=\"uptime\" data-start=\"").append(up).append("\">Uptime: ").append(uptime(up)).append("</span>")
          .append("<span class=\"sep\">|</span><span class=\"stat-ver\">Ignition Build ").append(esc(GatewayHook.getIgnitionVersion())).append("</span>")
          .append("<span class=\"sep\">|</span><span class=\"stat-ver\">Quake II Module Build ").append(esc(GatewayHook.getModuleVersion())).append("</span>")
          .append("<span class=\"sep\">|</span><span>Game Data: ")
          .append(ready ? "<span class=\"ok\">Ready</span>" : esc(capitalize(status))).append("</span>")
          .append("<span class=\"stat-links\">")
          .append("<a class=\"stat-link\" href=\"/system/quake2/controls\" target=\"_blank\" rel=\"noopener\">[Controls Help]</a>")
          .append(admin ? "<a class=\"stat-link\" href=\"/system/quake2/metrics\">[Metrics]</a>" : "")
          .append("<a class=\"stat-link\" href=\"#\" id=\"adminLink\">[Admin Settings]</a>")
          .append("<a class=\"stat-link\" href=\"/system/quake2\">[Refresh]</a>")
          .append("</span></div>");

        if ("no game data".equals(status)) {
            sb.append("<div class=\"warn\">No game data: copy your Quake II baseq2 paks to the gateway's user-lib/quake2/baseq2/ ")
              .append("(scripts/import-game-data and deploy-assets). They are picked up without a restart.</div>");
        } else if ("game data error".equals(status)) {
            sb.append("<div class=\"warn\">The game data can't be used: ")
              .append(admin ? esc(m.error()) : "see the gateway log")
              .append(". Copy it again; the module tries again when it changes.</div>");
        } else if ("error".equals(status)) {
            sb.append("<div class=\"warn\">The module could not start its games. Check the gateway log.</div>");
        } else if (!ready) {
            sb.append("<div class=\"warn\">Getting ready: ").append(esc(status))
              .append("... (a first start prepares the game data for browsers: a minute or two, more on a small gateway)</div>");
        }

        // Player bar: what this browser plays with (static/start.js keeps it in the browser). Music &
        // Movies: what the browser downloads besides the game itself (client/q2data.js), with sizes
        // (each game's sizes are on its Game option; start.js relabels these when the game changes).
        // Frame Rate: the browser's frame rate cap (client/q2pace.js). Diagnostics: stalls recorded
        // in detail and logged, and F8 marks (client/q2diag.js)
        // The player: anonymous (saves last as long as the game) or signed in (Players: kept until
        // the admin's days after the player's last game, or forever)
        long music = ready ? m.extrasMB("baseq2", "music") : 0;
        long movies = ready ? m.extrasMB("baseq2", "movies") : 0;
        AccessControl.Settings st = m.access().getSettings();
        String note;
        if (me == null) {
            note = "Playing anonymously: you can save and load while you play, but <b>your saves are deleted when "
                    + "your game ends</b> (End Game, quitting from the menu, a new game, or " + plural(st.idleMinutes, "minute")
                    + " after you leave it). <b>Sign In</b> with a name and password to keep them, and to play them "
                    + "from any browser.";
        } else {
            note = "Signed in as <b>" + esc(me.name) + "</b> (" + plural(GameServer.saveCount(me.dir), "save")
                    + "): shown in the game as " + esc(me.name) + ", and your saves are kept on the gateway"
                    + (st.savesKeptDays > 0 ? " until <b>" + plural(st.savesKeptDays, "day") + "</b> after you last play" : "")
                    + ". Sign in with the same name and password in any browser to play them there.";
        }
        sb.append("<div class=\"card player-bar\"><div class=\"bar-title\">Player</div>")
          .append("<div class=\"field wide\"><div class=\"acct\" id=\"acct\"")
          .append(me != null ? " data-player=\"" + esc(me.name) + "\"" : "").append(">")
          .append(me != null ? "<span class=\"who signed\">" + esc(me.name) + "</span><button class=\"d-small-btn\" id=\"signOut\">Sign Out</button>"
                  : "<span class=\"who\">Anonymous</span><button class=\"d-small-btn\" id=\"signIn\">Sign In</button>")
          .append("</div></div>")
          .append(select("renderer", "Renderer", new String[][] {{"gles3", "OpenGL (WebGL 2)"}, {"soft", "Software"}}, "gles3"))
          .append(select("resolution", "Resolution", new String[][] {{"native", "Native"}, {"1280x960", "1280 x 960"},
                  {"1024x768", "1024 x 768"}, {"800x600", "800 x 600"}, {"640x480", "640 x 480"}}, "native"))
          .append(select("extras", "Music & Movies", new String[][] {{"all", "Music and movies" + mb(music + movies)},
                  {"music", "Music only" + mb(music)}, {"none", "Neither"}}, "music"))
          .append(select("fps", "Frame Rate", new String[][] {{"120", "Up to 120"}, {"60", "Up to 60"}, {"display", "Display rate"}}, "120"))
          .append(select("diag", "Diagnostics", new String[][] {{"off", "Off"}, {"on", "On"}}, "off"))
          .append("<div class=\"muted bar-note\">").append(note).append("</div>")
          .append("</div>");

        // This browser's newest game, for Continue; without one, the signed-in player's newest save
        String mine = null, mineDir = null;
        for (GameServer g : list) {
            // Signed in: not an anonymous game whose saves aren't theirs (they would go with it)
            boolean notTheirs = me != null && !g.keepsSaves() && !g.keepsSavesFor(me.dir);
            if (browser != null && browser.equals(g.owner()) && !notTheirs) {
                mine = g.id();
                mineDir = g.game();
            }
        }
        List<String> playable = ready ? m.playableGames() : List.of();
        List<Players.Save> saves = me != null ? Players.saves(me) : List.of();
        Players.Save newest = null;
        for (Players.Save s : saves) {
            if (playable.contains(s.game)) {
                newest = s;
                break;
            }
        }
        // The games it can start (start.js lists the chosen one's levels under Level)
        StringBuilder gameSelect = new StringBuilder("<div class=\"field\"><label for=\"game\">Game</label><select id=\"game\">");
        for (String g : ready ? m.playableGames() : List.of("baseq2")) {
            gameSelect.append("<option value=\"").append(esc(g)).append("\"")
                      .append(" data-music=\"").append(m.extrasMB(g, "music")).append("\" data-movies=\"")
                      .append(m.extrasMB(g, "movies")).append("\"").append(g.equals("baseq2") ? " selected" : "")
                      .append(">").append(esc(Quake2Module.GAME_TITLES.getOrDefault(g, g))).append("</option>");
        }
        gameSelect.append("</select></div>");
        String disabled = ready ? "" : " disabled";
        sb.append("<div class=\"cards\">")
          .append("<div class=\"card\"><div class=\"card-title\">Single Player</div><div class=\"fields\">")
          .append(gameSelect)
          .append(select("skill", "Skill", new String[][] {{"0", "Easy"}, {"1", "Medium"}, {"2", "Hard"}, {"3", "Hard+"}}, "1"))
          .append(select("startMap", "Level", new String[][] {{"base1", "base1 (Outer Base)"}}, "base1"))
          .append("</div>")
          .append("<label class=\"check\" style=\"margin:12px 0 0 0\" ")
          .append("title=\"Every weapon with full ammo, body armor (200) and 100 health as the level begins. No keys or powerups. ")
          .append("Not when loading a save. Off: the blaster alone, as Quake II itself starts a level.\">")
          .append("<input type=\"checkbox\" id=\"loadout\"> Start with Full Health, Armor and Weapons</label>")
          .append("<div class=\"btn-row\"><button class=\"btn\" id=\"spStart\"").append(disabled).append(">Start Game</button>")
          .append("<button class=\"btn btn-alt\" id=\"spContinue\"")
          .append(mine != null ? " data-game=\"" + esc(mine) + "\" data-gamedir=\"" + esc(mineDir) + "\" title=\"Back to your running game\""
                  : newest != null ? " data-load=\"" + esc(newest.slot) + "\" data-loadgame=\"" + esc(newest.game)
                    + "\" title=\"No game running: loads your newest save, " + esc(saveLabel(m, newest)) + "\""
                  : " disabled title=\"" + (me != null ? "No game running, and no saves yet" : "No game of yours is running") + "\"")
          .append(">Continue My Game</button></div>")
          .append("<div class=\"error\" id=\"spErr\"></div>")
          .append("<div class=\"muted\">The game runs on the gateway; your browser draws it. A first visit downloads the ")
          .append("first map's data (about 25 MB) before play and the rest while you play.</div>")
          .append(me == null ? "<div class=\"muted anon-warn\">Anonymous: this game's saves are deleted when it ends.</div>" : "")
          .append("</div>");

        // Multiplayer: host a match (static/start.js fills the chosen game's maps for the mode)
        String[][] modes = m.ctfAvailable()
                ? new String[][] {{"deathmatch", "Deathmatch"}, {"coop", "Co-op"}, {"ctf", "ThreeWave CTF"}}
                : new String[][] {{"deathmatch", "Deathmatch"}, {"coop", "Co-op"}};
        StringBuilder mpGames = new StringBuilder();
        for (String g : ready ? m.playableGames() : List.of("baseq2")) {
            mpGames.append("<option value=\"").append(esc(g)).append("\">").append(esc(Quake2Module.GAME_TITLES.getOrDefault(g, g)))
                   .append("</option>");
        }
        // Name in Matches: the name other players see (the signed-in player's own name, fixed)
        sb.append("<div class=\"card\"><div class=\"card-title\">Multiplayer</div><div class=\"fields\">")
          .append("<div class=\"field\"><label for=\"name\">Name in Matches</label><input type=\"text\" id=\"name\" maxlength=\"15\" ")
          .append(me != null ? "value=\"" + esc(me.name) + "\" disabled style=\"opacity:.75\" title=\"Your sign-in name\" "
                  : "placeholder=\"Shown to other players\" ")
          .append("autocomplete=\"off\" spellcheck=\"false\"></div>")
          .append(select("mpMode", "Mode", modes, "deathmatch"))
          .append("<div class=\"field not-ctf\"><label for=\"mpGame\">Game</label><select id=\"mpGame\">").append(mpGames).append("</select></div>")
          .append("<div class=\"field\"><label for=\"mpMap\">Map</label><select id=\"mpMap\"></select></div>")
          .append(select("mpMax", "Max Players", new String[][] {{"2", "2"}, {"4", "4"}, {"8", "8"}, {"16", "16"}}, "8"))
          .append("<div class=\"field dm-only\"><label for=\"mpFrag\">Frag Limit</label><input type=\"number\" id=\"mpFrag\" min=\"0\" max=\"999\" value=\"20\"></div>")
          .append("<div class=\"field dm-only\"><label for=\"mpTime\">Time Limit (Minutes)</label><input type=\"number\" id=\"mpTime\" min=\"0\" max=\"999\" value=\"15\"></div>")
          .append("<div class=\"field coop-only\"><label for=\"mpSkill\">Skill</label><select id=\"mpSkill\">")
          .append("<option value=\"0\">Easy</option><option value=\"1\" selected>Medium</option><option value=\"2\">Hard</option><option value=\"3\">Hard+</option></select></div>")
          .append("</div>");
        if (admin) {
            sb.append("<label class=\"check\" style=\"margin-top:14px\" title=\"Admin only: the match keeps running with no players until you end it\">")
              .append("<input type=\"checkbox\" id=\"mpPersist\"> Keep Running When Empty (Admin)</label>");
        }
        sb.append("<div class=\"btn-row\"><button class=\"btn\" id=\"mpHost\"").append(disabled).append(">Host and Play</button>")
          .append("<button class=\"btn btn-alt\" id=\"mpServer\"").append(disabled).append(">Start Server Only</button></div>")
          .append("<div class=\"error\" id=\"mpErr\"></div>")
          .append("<div class=\"muted\">Host and Play starts the match and joins it. Start Server Only starts it for others: ")
          .append("share it with Link below. Limits of 0 mean none.</div></div>")
          .append("</div>");
        sb.append("<script type=\"application/json\" id=\"mpMaps\">").append(mapsJson(m, ready)).append("</script>");

        // Saves: a signed-in player's, newest first, to load (a new game from the save) or delete
        sb.append("<div class=\"card\"><div class=\"card-title\">Saves</div>");
        if (me == null) {
            sb.append("<div class=\"muted\">You're playing anonymously, so your saves aren't kept: each game's go with it. ")
              .append("<a href=\"#\" class=\"stat-link\" id=\"savesSignIn\">[Sign In]</a> with a name and password to keep them, ")
              .append("and they're listed here to load or delete, from any browser.</div>");
        } else if (saves.isEmpty()) {
            sb.append("<div class=\"muted\">No saves yet. Save in the game (Esc, then Game, or F6 for a quick save); each level ")
              .append("change also saves one. They're listed here to load or delete, from any browser you sign in from.</div>");
        } else {
            sb.append("<div class=\"saves\" id=\"saves\">");
            for (Players.Save s : saves) {
                String title = s.map.isEmpty() ? "" : m.mapTitle(s.game, s.map);
                sb.append("<div class=\"save\" data-save=\"").append(esc(s.slot)).append("\" data-game=\"").append(esc(s.game)).append("\">")
                  .append("<div class=\"save-text\"><div class=\"save-name\">").append(esc(saveName(s.slot))).append("</div>")
                  .append("<div class=\"save-level\">").append(s.map.isEmpty() ? "&ndash;"
                          : title.isEmpty() ? esc(s.map) : esc(title) + " (" + esc(s.map) + ")").append("</div>")
                  .append(s.game.equals("baseq2") ? "" : "<div class=\"save-game\">"
                          + esc(Quake2Module.GAME_TITLES.getOrDefault(s.game, s.game)) + "</div>")
                  .append("<div class=\"save-when\" data-time=\"").append(s.time).append("\"></div></div>")
                  .append("<div class=\"save-actions\"><button class=\"btn save-load\"")
                  .append(playable.contains(s.game) ? "" : " disabled title=\"This game's data isn't on the gateway\"")
                  .append(">Load</button><button class=\"d-small-btn save-delete\">Delete</button></div></div>");
            }
            int days = m.access().getSettings().savesKeptDays;
            sb.append("</div><div class=\"muted saves-note\">").append(plural(saves.size(), "save"))
              .append(", newest first. <b>Load</b> starts a game from the save (it ends the game you have running). ")
              .append("Your saves are kept on the gateway").append(days > 0 ? " until " + plural(days, "day") + " after you last play" : "")
              .append(", for any browser you sign in from.</div>");
        }
        sb.append("<div class=\"error\" id=\"savesErr\"></div></div>");

        // Matches: join under the sign-in name or Name in Matches
        sb.append("<div class=\"card\"><div class=\"card-title\">Matches</div>");
        if (matches.isEmpty()) {
            sb.append("<div class=\"muted\">No matches running. Host one under Multiplayer.</div>");
        } else {
            sb.append("<div class=\"table-wrap\"><table><tr><th>Match</th><th>Mode</th><th>Map</th><th>Players</th>")
              .append("<th title=\"The game's server, percent of one core\">CPU</th><th>Memory</th><th></th></tr>");
            for (GameServer g : matches) {
                List<String> players = g.playerNames();
                boolean host = browser != null && browser.equals(g.host());
                String modeLabel = g.game().equals("ctf") ? "ThreeWave CTF" : g.mode() == GameServer.Mode.COOP ? "Co-op" : "Deathmatch";
                String limits = g.mode() == GameServer.Mode.DEATHMATCH
                        ? (g.fragLimit() > 0 ? g.fragLimit() + " frags" : "") + (g.fragLimit() > 0 && g.timeLimit() > 0 ? ", " : "")
                          + (g.timeLimit() > 0 ? g.timeLimit() + " min" : "")
                        : SKILLS[Math.max(0, Math.min(3, g.skill()))];
                String title = m.mapTitle(g.game(), g.map());
                sb.append("<tr data-match=\"").append(esc(g.id())).append("\"><td>").append(esc(g.id()))
                  .append(g.player() != null ? "<br><span class=\"muted\">by " + esc(g.player()) + "</span>" : "")
                  .append("</td><td>").append(modeLabel).append("<br><span class=\"muted\">")
                  .append(g.game().equals("ctf") ? "" : esc(Quake2Module.GAME_TITLES.getOrDefault(g.game(), g.game())) + (limits.isEmpty() ? "" : ", "))
                  .append(esc(limits)).append(g.persistent() ? ", Always On" : "").append("</span></td><td>")
                  .append(esc(g.map())).append(title.isEmpty() ? "" : "<br><span class=\"muted\">" + esc(title) + "</span>")
                  .append("</td><td>").append(players.size()).append(" / ").append(g.maxPlayers());
                if (!players.isEmpty()) {
                    sb.append("<br><span class=\"muted\">").append(esc(String.join(", ", players))).append("</span>");
                }
                sb.append("</td><td>").append(String.format(Locale.ROOT, "%.0f%%", g.cpuPercent())).append("</td><td>")
                  .append(g.memoryBytes() == 0 ? "" : (g.memoryBytes() >> 20) + " MB").append("</td><td class=\"nowrap\">")
                  .append("<button class=\"join-btn\" data-match=\"").append(esc(g.id())).append("\"")
                  .append(players.size() >= g.maxPlayers() ? " disabled title=\"Full\"" : "").append(">Join</button>")
                  .append("<button class=\"link-btn\" data-match=\"").append(esc(g.id())).append("\" title=\"Copy a link to this match\">Link</button>");
                if (host || admin) {
                    sb.append("<button class=\"end-btn\" data-game=\"").append(esc(g.id())).append("\"")
                      .append(host ? " data-match=\"1\"" : " data-other=\"1\"").append(">End</button>");
                }
                sb.append("</td></tr>");
            }
            sb.append("</table></div>");
        }
        sb.append("<div class=\"error\" id=\"joinErr\"></div></div>");

        // Games
        sb.append("<div class=\"card\"><div class=\"card-title\">Games</div>");
        if (list.isEmpty()) {
            sb.append("<div class=\"muted\">No games running.</div>");
        } else {
            sb.append("<div class=\"table-wrap\"><table><tr><th>Game</th><th>Player</th><th>Map</th><th>Skill</th><th>Status</th>")
              .append("<th>Renderer</th><th title=\"The game's server, percent of one core\">CPU</th><th>Memory</th>")
              .append("<th title=\"To / from the player's browser\">Traffic</th><th></th></tr>");
            for (GameServer g : list) {
                boolean own = browser != null && browser.equals(g.owner());
                sb.append("<tr><td>").append(esc(g.id())).append("</td><td>")
                  .append(g.player() != null ? esc(g.player()) : "<span class=\"muted\">Anonymous</span>").append("</td><td>")
                  .append(esc(g.map()))
                  .append(g.game().equals("baseq2") ? "" : " <span class=\"muted\">(" + esc(Quake2Module.GAME_TITLES.getOrDefault(g.game(), g.game())) + ")</span>")
                  .append("</td><td>").append(SKILLS[Math.max(0, Math.min(3, g.skill()))]).append("</td><td>")
                  .append(g.players() == 0 ? "Paused (no page)" : g.paused() ? "Loading" : "Playing").append("</td><td>")
                  .append("soft".equals(g.renderer()) ? "Software" : "gles3".equals(g.renderer()) ? "OpenGL" : "").append("</td><td>")
                  .append(String.format(Locale.ROOT, "%.0f%%", g.cpuPercent())).append("</td><td>")
                  .append(g.memoryBytes() == 0 ? "" : (g.memoryBytes() >> 20) + " MB").append("</td><td class=\"nowrap\">")
                  .append(String.format(Locale.ROOT, "%.1f / %.1f KB/s", g.downKBs(), g.upKBs())).append("</td><td class=\"nowrap\">");
                if (own) {
                    sb.append("<a href=\"/system/quake2/client/index.html?game=").append(esc(g.id()))
                      .append("&amp;gamedir=").append(esc(g.game())).append("\">Open</a>");
                }
                if (own || admin) {   // the admin ends any game; only its own browser opens one
                    sb.append("<button class=\"end-btn\" data-game=\"").append(esc(g.id())).append("\"")
                      .append(own ? "" : " data-other=\"1\"").append(g.keepsSaves() ? "" : " data-anon=\"1\"")
                      .append(">End</button>");
                }
                sb.append("</td></tr>");
            }
            sb.append("</table></div>");
        }
        Runtime rt = Runtime.getRuntime();
        double cpu = Quake2Module.processCpuPercent();
        sb.append("<div class=\"muted\" style=\"margin-top:12px\">Gateway: ").append(rt.availableProcessors()).append(" Cores")
          .append(cpu < 0 ? "" : String.format(Locale.ROOT, " &middot; CPU %.0f%%", cpu))
          .append(String.format(Locale.ROOT, " &middot; Memory %.1f / %.1f GB", (rt.totalMemory() - rt.freeMemory()) / 1073741824.0,
                  rt.maxMemory() / 1073741824.0))
          .append(String.format(Locale.ROOT, " &middot; Game data served %.1f MB", m.metrics().bytesServed() / 1048576.0))
          .append("</div><div class=\"error\" id=\"endErr\"></div></div>");

        sb.append(footer(m));
        if (!ready) {   // reloads until ready, but not while a dialog is open
            sb.append("<script>setInterval(() => { if (!document.querySelector('.dialog.visible')) location.reload(); }, 5000);</script>");
        }
        sb.append("<script src=\"/system/quake2/static/start.js\"></script>")
          .append("<script src=\"/system/quake2/static/admin.js\"></script>");
        return sb.append("</div></body></html>").toString();
    }

    /** A page's head in the start page's style (with more CSS of its own), and the body's start. */
    static String head(String title, String css) {
        return "<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"UTF-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
                + "<title>" + esc(title) + "</title><style>" + STYLE + DIALOG_STYLE + css + "</style></head><body>";
    }

    /** The header: emblem, title, the module, its author, and the gateway's own logos under it. */
    static String header(Quake2Module m) {
        StringBuilder sb = new StringBuilder("<div class=\"header\"><div class=\"header-row\">")
          .append("<img class=\"header-logo\" src=\"/system/quake2/static/quake2-emblem.jpg\" alt=\"Quake II\">")
          .append("<div class=\"header-text\"><div class=\"header-title\">Ignition Quake II</div>")
          .append("<div class=\"header-desc\">Perspective Gateway Module</div>")
          .append("<div class=\"header-credit\">by <a href=\"https://github.com/DivCurl\" target=\"_blank\" rel=\"noopener\">DivCurl</a></div>")
          .append("</div></div>");
        List<String> logos = m != null ? m.brandingFiles() : List.of();
        if (!logos.isEmpty()) {
            sb.append("<div class=\"branding-row\">");
            for (String f : logos) {
                sb.append("<img class=\"branding-logo\" src=\"/system/quake2/branding/").append(esc(urlPart(f)))
                  .append("\" alt=\"\" onerror=\"this.style.display='none'\">");
            }
            sb.append("</div>");
        }
        return sb.append("</div>").toString();
    }

    /** The footer, with the connection log's notice while it records (Admin Settings). */
    static String footer(Quake2Module m) {
        return "<div class=\"footer\"><div class=\"footer-note\">IGNITION QUAKE II &nbsp;&middot;&nbsp; GNU GPL v3 &nbsp;&middot;&nbsp; "
                + "<a href=\"https://github.com/DivCurl/ignition-quake2\" target=\"_blank\" rel=\"noopener\">github.com/DivCurl/ignition-quake2</a>"
                + " &nbsp;&middot;&nbsp; <a href=\"/system/quake2/licenses\" target=\"_blank\" rel=\"noopener\">Licenses</a></div>"
                + (m != null && m.connections().recording()
                        ? "<div class=\"footer-notice\">This gateway records connections (address, time, name) for its admin.</div>" : "")
                + "</div>";
    }

    /** {title, note or null, then key/action pairs}. Keys: " / " and " + " separate key caps. */
    private static final String[][][] CONTROLS = {
        {{"Movement", null},
            {"W / Up", "Move forward"},
            {"S / Down", "Move back"},
            {"A / ,", "Strafe left"},
            {"D / .", "Strafe right"},
            {"Left / Right", "Turn"},
            {"Alt (hold) + Left / Right", "Strafe instead of turning"},
            {"Shift (hold)", "Run"},
            {"Space / Right mouse", "Jump; swim up in water"},
            {"C", "Crouch; swim down in water"}},
        {{"Looking", "Mouse look is always on."},
            {"Mouse", "Look around"},
            {"PgDn", "Look up"},
            {"Del", "Look down"},
            {"End", "Center the view"},
            {"Ins (hold)", "Keyboard look: Up and Down look instead of moving"}},
        {{"Weapons", null},
            {"Left mouse / Ctrl", "Fire"},
            {"1 - 0", "Blaster, shotgun, super shotgun, machinegun, chaingun, grenade launcher, rocket launcher, HyperBlaster, railgun, BFG10K"},
            {"Mouse wheel", "Next / previous weapon"},
            {"/", "Next weapon"},
            {"G", "Throw a grenade"}},
        {{"Items", null},
            {"Tab", "Inventory"},
            {"[ / ]", "Previous / next item"},
            {"Enter", "Use the item"},
            {"' / Backspace", "Drop the item"},
            {"Q / B / I / P", "Quad damage, rebreather, invulnerability, power shield"},
            {"F1", "Help computer: objectives"}},
        {{"Game and menus", null},
            {"Esc", "Menu"},
            {"` / ~", "Console"},
            {"F4", "Key bindings"},
            {"+ / -", "Bigger / smaller view"},
            {"Pause", "Pause"},
            {"T", "Say something"},
            {"F2 / F3", "Save and load menus (saves are kept on the gateway)"},
            {"F6 / F9", "Quick save / quick load"}},
    };

    /** The Controls Help page: Quake II's own defaults, with WASD and mouse buttons on top. */
    static String controls() {
        StringBuilder sections = new StringBuilder();
        for (String[][] sec : CONTROLS) {
            sections.append("<section class=\"sec\"><h2>").append(esc(sec[0][0])).append("</h2>");
            if (sec[0][1] != null) {
                sections.append("<p class=\"note\">").append(esc(sec[0][1])).append("</p>");
            }
            sections.append("<table>");
            for (int i = 1; i < sec.length; i++) {
                sections.append("<tr><td class=\"keys\">").append(keyCaps(sec[i][0])).append("</td><td>")
                        .append(esc(sec[i][1])).append("</td></tr>");
            }
            sections.append("</table></section>");
        }
        return ("<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"UTF-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
                + "<title>Ignition Quake II - Controls</title><style>"
                + "* { margin: 0; padding: 0; box-sizing: border-box; }\n"
                + "body { background: #0d0d0d; color: #c8c8c8; font-family: 'Courier New', monospace; padding: 24px; line-height: 1.45; }\n"
                + ".wrap { max-width: 1040px; margin: 0 auto; }\n"
                + "header { display: flex; align-items: center; gap: 16px; flex-wrap: wrap; border-bottom: 2px solid ACCENT; padding-bottom: 12px; margin-bottom: 18px; }\n"
                + "header img { height: 44px; width: auto; border-radius: 2px; }\n"
                + "h1 { color: ACCENT; font-size: 26px; letter-spacing: 6px; text-transform: uppercase; }\n"
                + "header a { color: #e8a33d; text-decoration: none; font-size: 13px; letter-spacing: 1px; margin-left: auto; }\n"
                + "header a:hover { text-decoration: underline; }\n"
                + ".intro { color: #b4b4b4; font-size: 13px; margin-bottom: 22px; max-width: 80ch; }\n"
                + ".grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(320px, 1fr)); gap: 16px; }\n"
                + ".sec { background: #111; border: 1px solid #2a2a2a; padding: 16px 18px; }\n"
                + "h2 { color: ACCENT; font-size: 13px; letter-spacing: 3px; text-transform: uppercase; padding-bottom: 8px; margin-bottom: 10px; border-bottom: 1px solid #2a2a2a; }\n"
                + ".note { color: #9a9a9a; font-size: 12px; margin: -2px 0 10px 0; }\n"
                + "table { width: 100%; border-collapse: collapse; }\n"
                + "td { padding: 5px 0; font-size: 13px; vertical-align: top; border-bottom: 1px solid #1c1c1c; }\n"
                + "tr:last-child td { border-bottom: none; }\n"
                + "td.keys { width: 44%; padding-right: 12px; color: #eee; }\n"
                + "kbd { display: inline-block; background: #1d1d1d; border: 1px solid #444; border-bottom-width: 2px; padding: 0 6px; font: 12px 'Courier New', monospace; color: #eee; margin: 1px 0; }\n"
                + ".qual { color: #9a9a9a; }\n"
                + ".tips { margin-top: 16px; background: #1a0a00; border: 1px solid #663300; color: #e0b080; padding: 12px 18px; font-size: 13px; }\n"
                + ".tips h2 { color: #ff8844; border-bottom-color: #663300; }\n"
                + ".tips li { margin: 4px 0 4px 18px; }\n"
                + "</style></head><body><div class=\"wrap\">"
                + "<header><img src=\"/system/quake2/static/quake2-icon.jpg\" alt=\"\"><h1>Controls</h1>"
                + "<a href=\"/system/quake2\">&larr; Back to Quake II</a></header>"
                + "<p class=\"intro\">Keyboard and mouse controls. These are Quake II's own defaults with modern "
                + "WASD movement and mouse buttons on top. Binds you change in the game's Options menu or "
                + "console are kept by your browser and apply to your games.</p>"
                + "<div class=\"grid\">" + sections + "</div>"
                + "<div class=\"tips\"><h2>Tips</h2><ul>"
                + "<li>Click the game to capture the mouse. <kbd>Esc</kbd> then releases the mouse instead of "
                + "opening the menu; click the game again to carry on.</li>"
                + "<li>Most browsers close the tab on <kbd>Ctrl</kbd>+<kbd>W</kbd> and won't let a page stop it, "
                + "so firing with <kbd>Ctrl</kbd> while moving with <kbd>W</kbd> can close the game. Fire with the "
                + "mouse instead. In Chrome or Edge, <b>Fullscreen</b> at the top of the game keeps these keys, "
                + "and <kbd>Esc</kbd>, in the game when the gateway is on HTTPS or localhost (hold <kbd>Esc</kbd> "
                + "to leave full screen).</li>"
                + "<li>Browsers may keep <kbd>F5</kbd>, <kbd>F11</kbd> and <kbd>F12</kbd> for themselves.</li>"
                + "<li>The renderer (OpenGL or Software) can also be switched in the game's Video menu; the page "
                + "reloads and you carry on where you were.</li>"
                + "<li>Your settings and the game data are kept per browser: another browser or device starts afresh.</li>"
                + "</ul></div>"
                + "<p class=\"intro\" style=\"margin-top:16px\"><a href=\"/system/quake2/licenses\">Licenses</a></p>"
                + "</div></body></html>").replace("ACCENT", ACCENT);
    }

    /** {file in the jar's licenses/, what, license and where it is used} */
    private static final String[][] LICENSES = {
        {"LICENSE", "Ignition Quake II", "GNU General Public License v3 or later: this module's gateway code and the browser client's page and scripts, and the module as a whole. The game engines it runs are GPL v2 works: their platform code is GPL v2 or later (CREDITS)"},
        {"CREDITS.md", "Credits", "Every component, its authors and its license; the terms of the Quake II emblem (id Software's artwork, not covered by the GPL)"},
        {"yamagi-quake2.txt", "Yamagi Quake II 8.70", "GNU GPL v2 or later, with the licenses of the code it includes (Info-ZIP, zlib, stb, miniz, GLAD): the game's engine on the gateway and the browser client"},
        {"yamagi-games.txt", "The Reckoning, Ground Zero and ThreeWave CTF game code", "GNU GPL v2: Yamagi's xatrix 2.17, rogue 2.16 and ctf 1.13, each in an engine of its own on the gateway"},
        {"qwasm2.txt", "Qwasm2", "GNU GPL v2 or later: the browser port of Yamagi Quake II, in the browser client"},
        {"emscripten.txt", "Emscripten 7.0.1 and musl", "MIT or University of Illinois/NCSA; musl, MIT: the browser client's runtime and C library"},
        {"sdl2.txt", "SDL 2.32.10", "zlib License: in the browser client"},
        {"wasi-libc.txt", "wasi-libc (wasi-sdk 34) and musl", "Apache License 2.0 with LLVM Exceptions, Apache 2.0 or MIT: the engine's C library"},
        {"chicory.txt", "Chicory 1.7.5", "Apache License 2.0: runs the engine in the gateway's Java"},
        {"asm.txt", "ASM 9.9.1", "BSD 3-Clause License: used by Chicory's compiler"},
    };

    /** The licenses page: this module's and those of what it includes, each text served from the jar. */
    static String licenses() {
        StringBuilder rows = new StringBuilder();
        for (String[] l : LICENSES) {
            rows.append("<tr><td class=\"keys\"><a href=\"/system/quake2/licenses/").append(esc(l[0])).append("\">")
                .append(esc(l[1])).append("</a></td><td>").append(esc(l[2])).append("</td></tr>");
        }
        return ("<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"UTF-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
                + "<title>Ignition Quake II - Licenses</title><style>"
                + "* { margin: 0; padding: 0; box-sizing: border-box; }\n"
                + "body { background: #0d0d0d; color: #c8c8c8; font-family: 'Courier New', monospace; padding: 24px; line-height: 1.45; }\n"
                + ".wrap { max-width: 1040px; margin: 0 auto; }\n"
                + "header { display: flex; align-items: center; gap: 16px; flex-wrap: wrap; border-bottom: 2px solid ACCENT; padding-bottom: 12px; margin-bottom: 18px; }\n"
                + "header img { height: 44px; width: auto; border-radius: 2px; }\n"
                + "h1 { color: ACCENT; font-size: 26px; letter-spacing: 6px; text-transform: uppercase; }\n"
                + "header a { margin-left: auto; }\n"
                + "a { color: #e8a33d; text-decoration: none; font-size: 13px; letter-spacing: 1px; }\n"
                + "a:hover { text-decoration: underline; }\n"
                + ".intro { color: #b4b4b4; font-size: 13px; margin-bottom: 18px; max-width: 90ch; }\n"
                + ".sec { background: #111; border: 1px solid #2a2a2a; padding: 16px 18px; }\n"
                + "table { width: 100%; border-collapse: collapse; }\n"
                + "td { padding: 7px 0; font-size: 13px; vertical-align: top; border-bottom: 1px solid #1c1c1c; }\n"
                + "tr:last-child td { border-bottom: none; }\n"
                + "td.keys { width: 34%; padding-right: 14px; }\n"
                + "</style></head><body><div class=\"wrap\">"
                + "<header><img src=\"/system/quake2/static/quake2-icon.jpg\" alt=\"\"><h1>Licenses</h1>"
                + "<a href=\"/system/quake2\">&larr; Back to Quake II</a></header>"
                + "<p class=\"intro\">This module is free software under the GNU General Public License v3 or later. "
                + "It includes the components below, each under its own license; the full texts are here. Its source code, "
                + "with the patches it applies to Yamagi Quake II, is at "
                + "<a href=\"https://github.com/DivCurl/ignition-quake2\" target=\"_blank\" rel=\"noopener\">github.com/DivCurl/ignition-quake2</a>; "
                + "the components' sources at the versions named. Quake II's game data is not included: it is id Software's, "
                + "supplied by whoever installs the module.</p>"
                + "<div class=\"sec\"><table>" + rows + "</table></div>"
                + "</div></body></html>").replace("ACCENT", ACCENT);
    }

    /** Wraps each key name in &lt;kbd&gt;; " / ", " + " and ", " stay as text, "(hold)" as a gray qualifier. */
    private static String keyCaps(String keys) {
        if (keys.equals("Mouse") || keys.equals("Mouse wheel")) {
            return esc(keys);
        }
        StringBuilder out = new StringBuilder();
        for (String part : keys.split("((?<= / )|(?= / )|(?<= \\+ )|(?= \\+ )|(?<=, )|(?=, ))")) {
            if (part.equals(" / ") || part.equals(" + ") || part.equals(", ")) {
                out.append(esc(part));
            } else if (part.endsWith(" (hold)")) {
                out.append("<kbd>").append(esc(part.substring(0, part.length() - 7))).append("</kbd> ")
                   .append("<span class=\"qual\">(hold)</span>");
            } else if (part.endsWith(" mouse")) {
                out.append(esc(part));
            } else {
                out.append("<kbd>").append(esc(part)).append("</kbd>");
            }
        }
        return out.toString();
    }

    private static String select(String id, String label, String[][] options, String selected) {
        return select(id, label, options, selected, false);
    }

    private static String select(String id, String label, String[][] options, String selected, boolean disabled) {
        StringBuilder sb = new StringBuilder("<div class=\"field\"><label for=\"").append(id).append("\">").append(esc(label))
                .append("</label><select id=\"").append(id).append("\"").append(disabled ? " disabled" : "").append(">");
        for (String[] o : options) {
            sb.append("<option value=\"").append(esc(o[0])).append("\"").append(o[0].equals(selected) ? " selected" : "")
              .append(">").append(esc(o[1])).append("</option>");
        }
        return sb.append("</select></div>").toString();
    }

    private static String mb(long mb) {
        return mb > 0 ? " (" + mb + " MB)" : "";
    }

    /** A save's name by its slot: "Autosave" (save0, made on entering a level), "Quick Save", "Save 3". */
    static String saveName(String slot) {
        return slot.equals("save0") ? "Autosave" : slot.equals("quick") ? "Quick Save" : "Save " + slot.substring(4);
    }

    /** "Quick Save · Installation (base2)". */
    private static String saveLabel(Quake2Module m, Players.Save s) {
        String title = s.map.isEmpty() ? "" : m.mapTitle(s.game, s.map);
        return saveName(s.slot) + (s.map.isEmpty() ? "" : " \u00b7 " + (title.isEmpty() ? s.map : title + " (" + s.map + ")"));
    }

    /** "1 save", "6 saves". */
    private static String plural(long n, String what) {
        return n + " " + what + (n == 1 ? "" : "s");
    }

    /** A deathmatch map's name, by the games' own naming (the rest are campaign maps). */
    private static final java.util.regex.Pattern DM_MAP = java.util.regex.Pattern.compile("(q2dm|xdm|rdm|q2ctf|ctf|dm)\\d*");

    /**
     * The maps start.js offers, as JSON: for each game, "dm" (deathmatch maps first, then the
     * campaign's) and "coop" (the campaign in order) under Multiplayer, and "sp" (the campaign's
     * levels in order, without the deathmatch maps) for Single Player's Level, each [name, title].
     */
    static String mapsJson(Quake2Module m, boolean ready) {
        StringBuilder sb = new StringBuilder("{");
        List<String> gs = new java.util.ArrayList<>(ready ? m.playableGames() : List.of("baseq2"));
        if (ready && m.ctfAvailable()) {
            gs.add("ctf");
        }
        for (int i = 0; i < gs.size(); i++) {
            String g = gs.get(i);
            List<String> all = m.maps(g), dm = new java.util.ArrayList<>(), rest = new java.util.ArrayList<>();
            for (String map : all) {
                (DM_MAP.matcher(map).matches() ? dm : rest).add(map);
            }
            List<String> sp = new java.util.ArrayList<>(rest);
            dm.addAll(rest);
            sb.append(i > 0 ? "," : "").append(Json.string(g)).append(":{\"dm\":").append(mapList(m, g, dm))
              .append(",\"coop\":").append(mapList(m, g, all)).append(",\"sp\":").append(mapList(m, g, sp)).append('}');
        }
        // In a <script> element: no "</" can end it early
        return sb.append('}').toString().replace("</", "<\\/");
    }

    private static String mapList(Quake2Module m, String game, List<String> maps) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < maps.size(); i++) {
            sb.append(i > 0 ? "," : "").append('[').append(Json.string(maps.get(i))).append(',')
              .append(Json.string(m.mapTitle(game, maps.get(i)))).append(']');
        }
        return sb.append(']').toString();
    }

    /** A file name as a URL path part. */
    static String urlPart(String name) {
        return java.net.URLEncoder.encode(name, java.nio.charset.StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String uptime(long s) {
        long d = s / 86400, h = s / 3600 % 24, m = s / 60 % 60;
        return (d > 0 ? d + "d " : "") + (d > 0 || h > 0 ? h + "h " : "") + m + "m " + (s % 60) + "s";
    }

    private static String capitalize(String s) {
        return s == null || s.isEmpty() ? "" : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    static String esc(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
