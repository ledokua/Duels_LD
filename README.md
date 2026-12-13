# Duels_LD

Fabric (1.21.1) mod that adds matchmade PvP battles in arenas: 1v1/2v2 queues, Elo, 2v2 parties via Eden_LD, currency rewards, leaderboards, and VectorLib GUI screens.

## Features

### Matchmaking
1. 1v1 and 2v2 queues.
2. Players can be in both queues; once a match is found they are removed from all queues.
3. Elo-based matching with a range that expands over time (configurable).
4. Draws are decided by accumulated points.
5. If no arena is free, the match waits in a pending state until one opens.
6. `/duel leavequeue` leaves all queues.

### Arenas
1. WorldEdit-style `pos1`/`pos2` bounds per arena.
2. Multiple team spawns per team with captured facing (yaw/pitch); a random spawn is chosen per match.
3. Arena is locked while active; players are teleported back after the match.
   While a tournament runs, the arenas it rents (its arena list, else `activeArenas` arenas) take no other duels (1.16.0).
4. Players who leave the arena bounds are returned to their spawn, and take a configurable HP + match-point penalty (deters using out-of-bounds to escape to spawn).
5. Selection **wand** with a live block overlay and shift+scroll mode switching (bounds / spawns), plus a shift+RMB arena selection/rename screen.
6. `/duel arena gui` opens an arena manager screen; `/duel arena info <name>` prints a readiness summary.

### Battles
1. Configurable pre-fight countdown, then FIGHT.
2. Friendly fire disabled, colored teams, name tags hidden from other teams.
3. Players are healed and fed at the start (configurable); blacklisted effects are stripped, but player buffs are kept.
4. Each player's HP is stored before the battle and restored afterward, so a battle is not a free heal.
5. Configurable in-battle game mode (default ADVENTURE).
6. Death is intercepted: the player is eliminated and moved to spectator; the last team standing wins.
7. Points system: offense (damage), defense (blocked), support (healing), and a kill bonus — all weighted in config.
8. Disconnect grace: a disconnected player has a configurable window to reconnect before forfeiting (the timer pauses meanwhile).

### Ranked on rental builds (1.8.0, needs Eden_LD 1.3.120+)
1. Ranked 1v1 and 2v2 fights use rental builds. Casual and wager duels keep the player's own gear.
2. After the teleport, fighters stay frozen while Eden's rental picker opens. Each picks a preset (class and spells) from Kits_LD's kits `falleneden:rental/<level>/<preset>`.
   - The level is fixed: `rankedRental.level`, 25.
   - The time to pick is `rankedRental.pickSeconds`, 30.
   - A player who closes the picker can reopen it with `/duel pick`.
3. When everyone has picked, or time is up, Eden lends each fighter their build and puts their own items aside. Whoever didn't pick gets the preset recommended for their skill-tree class. Then the countdown runs.
4. Every end gives the items back: win, draw, forfeit, server stop. Offline players get them at their next login.
5. If a build can't be handed out, the match is cancelled with no result.
6. Results record the loadout: `DuelsApi.MatchRecord.loadout`, plus one line per match in `<world>/duels_ld/rental_results.jsonl` with kit, class, spells and damage dealt/taken per fighter.
7. Without Eden rental, or with no presets at the level, ranked fights use the players' own gear.

### Ranked fairness (1.10.0)
1. **Level sync:** ranked fighters count as level 25 for max health (`rankedLevelSync`).
   - The skill tree's +2 max HP per node is evened out to `level × healthPerSkillPoint` by a temporary modifier, from the teleport to the match end.
   - A reconnect within the grace puts it back. Other skill stats stay the player's own.
2. **Buff stash:** in ranked fights, buffs are put aside, not deleted (`buffStash`; `modes` default `ranked_1v1`, `ranked_2v2`).
   - When the fight starts, every effect is stored with its remaining time and removed, infinite candy buffs included. Only `keepEffects` stay.
   - Absorption and Candies_LD's candy hearts (AHP) are stored too.
   - When the match ends, whatever the result, the fight's buffs are cleared and the stored ones come back.
   - Players who were offline get them at their next login.

### Combat log (1.9.0, needs Arenas_LD with the combat-session API)
1. Fights are recorded by Arenas_LD's combat log, the same recorder its dungeon runs use. It records hits (raw → applied, and what blocked them), spell casts, effects, gear swaps and deaths for every fighter.
2. Recording starts when the countdown ends and stops when the match ends, before anyone is restored.
3. After the match every fighter gets a **[Fight details]** chat link (`/duel log <record>`). It opens Arenas' details screen with the Damage, Healing and Timeline tabs, with all fighters on one timeline.
4. The record id is kept in `DuelsApi.MatchRecord.combatLog`. Open it with `DuelsApi.openCombatLog(viewer, id)`. Fighters see their own matches; staff see any.
5. Ranked rental matches also take their totals into `rental_results.jsonl`: damage dealt and taken, healed, top hit and kills.
6. Cancelled matches and server stops store nothing. Without Arenas nothing is recorded.
7. Config: `combatLog.enabled`, and `combatLog.casual` / `combatLog.wager` for the unranked kinds. Ranked is always recorded while enabled.

### Parties (via Eden_LD)
1. Parties are Eden_LD's: players form them in Eden's hub (F4). Duels has no party commands of its own.
2. Only the party leader can queue for 2v2, and the party must have exactly 2 members. Members are notified.
3. Any change to the party's members drops it from the queue. Parties are not disbanded by a match.
4. Eden's friendly-fire protection between partymates and guildmates is suspended for match participants (reason `duels_ld:match`) until the match ends.
5. Without Eden_LD, 2v2 is solo-queue only.

### Elo, Stats & Leaderboards
1. Separate Elo for 1v1 and 2v2.
2. Elo changes announced after each match.
3. Wins/losses/draws per mode (since 1.4.0) plus all-time totals; `/duel stats` shows both with your rank.
4. `/duel leaderboard 1v1|2v2` shows the top 10. Only players with a match in that mode are ranked — looking at someone's rating no longer adds them.
5. The last 20 matches per player are kept (mode, result, rating change, teammates, opponents, duration).

### Wager duels (needs Eden_LD + Economy_LD)
Players stake items and/or coins on a 1v1. The winner takes both stakes, and every other ending
refunds them. The stakes sit in a crash-safe duel bank, and every number is in
`config/duels_ld/wager.json`. See [CHANGELOG.md](CHANGELOG.md) 1.6.0 and
[docs/PLAN-wager-duels.md](docs/PLAN-wager-duels.md).

### API
`net.ledok.duels_ld.api.DuelsApi` exposes stats, leaderboards/rank, match history, queue join/leave/state and match/queue events for other mods (Eden_LD's hub Duels tab uses it). See [API.md](API.md).

### Rewards (optional, via Economy_LD)
1. Currency paid out for win/loss/draw outcomes.
2. Reward is quality-scaled by match duration (AFK / instant-forfeit matches pay little to nothing).
3. Anti-farm limits: per-outcome daily caps, repeat-opponent decay, and an Elo gate that scales down rewards for stomping much weaker opponents.
4. A drawn match where nothing happened (a 0-0 stalemate below `drawMinPoints`) pays nothing.
5. Today's earned amount and remaining cap are shown on the matchmaking screen.
6. If Economy_LD is not installed, rewards are silently disabled.

### GUI
1. Player screens follow the Eden hub's theme (or use Duels' own Parchment, Modern or Vanilla; the header button switches).
1. Lobby/matchmaking screen (`B` keybind) — shows Elo and W/L/D per mode, queue timers, your Eden party, and coins earned today.
2. Admin GUI for matchmaking settings (`/duel admingui`) — durations, win-HP, scoring weights, and the out-of-bounds penalty.
3. Arena manager screen (`/duel arena gui`).

## Commands

1. `/duel stats` — your rating, rank and wins/losses/draws per mode, plus all-time totals.
2. `/duel leaderboard 1v1|2v2` — show the Elo top 10.
3. `/duel queue 1v1|2v2` — join a matchmaking queue.
4. `/duel leavequeue` — leave all queues.
5. `/duel pick` — reopen the rental build picker during a ranked match's pick phase.
6. `/duel log <record>` — open a fight's combat log; the [Fight details] chat link runs it.
7. `/duel admingui` — open the matchmaking admin GUI. *(op)*
8. `/duel reload` — reload the config from disk. *(op)*
9. `/duel arena ...` — arena management *(op)*, see below.

## Tournaments (1.11.0+)

1v1 single elimination, Bo1/3/5, with rental kits, bans and blind picks (Eden 1.3.159+) or own gear (copies, Eden
1.3.164+). Plan and rules: `docs/PLAN-tournament.md`.

Several tournaments can be open at once (1.13.0+), each with its own settings. A player is in only one tournament
that isn't finished. They can join another after they have left, been knocked out, or the first one has ended.
Semifinalists count as in until the end.

**Players:**
- `/duel tournament join [id]`: with no id, it joins the only tournament in registration. If there are several, it
  lists them with [Join] buttons.
- `/duel tournament leave` leaves your own tournament.
- `/duel tournament bracket [id]` opens the bracket screen (default: your own tournament, else the newest). With
  several open, the header has a switcher. `/duel tournament chat [id]` shows the chat version.
- `/duel tournament ready accept|decline`
- `/duel tournament watch <match> [id]` and `unwatch` (1.17.0): watch a running match in spectator mode, inside the
  arena's bounds. The bracket screen's match menu and the "match has begun" chat line have a [Watch] button too.
  - It is refused in a duel, a queue, a ready check of your own, a dungeon/raid or other BusyLib activity, while dead
    or while riding.
  - Where you stood and your game mode are saved to `<world>/data/duels_ld/spectators/<uuid>.json`. You go back on
    `unwatch`, when the match ends, at server stop, or 1 s after your next login (after a disconnect or a crash).
  - While watching you can't queue, take wagers or join a tournament. Your own tournament match takes you out first.
- With Eden 1.3.163+, each open tournament is a card in the hub's Activities tab (Register / Leave / Ready / Bracket).
  Home shows a card while registration is open and when your match is ready.
- Players who aren't in a tournament get a notice with [Join] and a toast in these cases:
  - when registration opens;
  - 60, 15 and 5 minutes before it ends;
  - about 5 s after login while registration is open.

**Staff** (node `duels_ld.tournament.admin`, or op):
- The Moderation window's **Tournaments** section (Eden 1.3.162+), or `/duel tournament admin`. A picker at the top
  chooses the tournament, and [New] creates another draft.
- `/duel tournament create [name]`, `list`
- `/duel tournament [id] settings|set <key> <value>|open|close|cancel|pause|resume`
- `/duel tournament [id] rewarditem <1-4> add|clear`: add a copy of the held item to a place's reward, or clear them
- `/duel tournament [id] start <match> [force [reason]]`, `award <match> <a|b> [reason]`, `restart <match>`,
  `dq <player>`
- `/duel tournament [id] kick <player> [block] [reason]` and `unblock <player>` (1.15.0): remove an entrant, online
  or offline, picked by entrant name.
  - In a draft or during registration the sign-up is removed. After registration closed it is a technical loss of
    the current pairing, and the player is out. A finished or cancelled tournament refuses it.
  - `block` keeps them from joining that tournament again (also from being put into an empty slot) until `unblock`.
  - The player gets "You were removed from tournament …" plus the reason: at once, or about 5 s after their next
    login. Each kick goes to the tournament's audit list and Eden's staff log (`tournament.kick`).
- The id (`t3`) goes first. Without it, these work only when exactly one tournament is open; `dq` then uses the
  player's own tournament, and `kick`/`unblock` the open tournament that lists that name.
- The admin panel's **Players** tab lists every entrant: an online dot, a status (withdrawn, out, in match) and
  [Remove], which asks for an optional reason and "Don't let them rejoin". Blocked players are listed below it with
  [Unblock]. The header shows "8 players · 6 online".

**Notable settings:**
- `minPlayers`: a hand-run tournament can't be closed with fewer entrants.
- `bansCarryOver` (1.17.0, default on): bans stay for the whole series for both players, and at least 3 kits always
  stay. Off: every round starts with no bans.
- **Rewards (1.14.0):**
  - `rewardCoins1..4` (LC) and up to 27 reward items per place go by Eden mail at the finish (Eden 1.3.165+ with
    Economy_LD). Online and offline players both get them, and a shared 3rd gives place 3's to both.
  - Items are added in the admin panel's Rewards group ([+ Held item] copies your main-hand stack; click a chip to
    remove it) or with `rewarditem`.
  - If mail can't be sent, the reward stays pending. It is retried at login and every 5 minutes while the player is
    online, with one console and staff-log warning.
  - `rewardCommand` to `rewardCommand4` still run as before, as an extra.
- `registrationMinutes` (0 = close by hand; max 10080): registration ends this many minutes after staff open it. Then
  the start works like a scheduled one (see below). Changing it after registration opened has no effect.
- `damageMultiplier`: all damage between the two fighters is multiplied by it (1 / 0.5 / 0.1). Eden's open-world PvP
  factor doesn't apply in duels, so the two don't stack.

**Scheduled tournaments** come from `config/duels_ld/tournament_schedule.json` (written disabled on first start;
`/duel reload` re-reads it):

```json
{ "zone": "Europe/Kyiv",
  "entries": [ { "id": "saturday", "enabled": true, "name": "Saturday Cup", "day": "SATURDAY", "time": "18:00",
                 "registrationHours": 6,
                 "settings": { "launchMode": "auto", "minPlayers": 8, "damageMultiplier": 0.5, "level": 25 } } ] }
```

- Registration opens `registrationHours` before the start.
- At the start the bracket is drawn if at least `minPlayers` registered players are online. Offline entrants are left
  out of the draw.
- With too few online, the start is postponed once by 15 min. If there are still too few, the tournament is cancelled
  and the registered players are told (the offline ones at their next login).
- `settings` holds only what differs from `config/duels_ld/tournament.json`. Any `/duel tournament set` key works.
- An occurrence is made only once. Other open tournaments don't hold it back.

## Arena Commands *(op)*

1. `/duel arena create <name>`
2. `/duel arena remove <name>`
3. `/duel arena pos1 <name>` — set bound 1 to your position.
4. `/duel arena pos2 <name>` — set bound 2 to your position.
5. `/duel arena addspawn <name> <team>` — add a spawn at your position/facing.
6. `/duel arena addspawn <name> <team> <pos>` — add a spawn at coordinates.
7. `/duel arena remspawn <name> <team> <pos>`
8. `/duel arena list`
9. `/duel arena info <name>` — bounds/spawns/ready/active summary.
10. `/duel arena wand [name]` — get the selection wand (optionally bound to an arena).
11. `/duel arena gui` — open the arena manager screen.

## Data Files

Persistence uses Minecraft's SavedData, stored under the world folder:

1. `world/data/duels_ld/arenas.dat`
2. `world/data/duels_ld/stats.dat`
3. `world/data/duels_ld/mmr.dat`
4. `world/data/duels_ld/backups.dat` — pending player restores (HP/position/game mode).
5. `world/data/duels_ld/rewards.dat` — daily reward tallies.
6. `config/duels_ld/matchmaking_config.json` — config (JSON; `/duel reload` re-reads it).
7. `world/data/duels_ld/tournaments/<id>.json` — one file per tournament (bracket, entrants, audit).
8. `config/duels_ld/tournament.json` — default tournament settings; `config/duels_ld/tournament_schedule.json` — the
   weekly schedule.

The config is grouped into sections: match formats (`oneVOne`, `twoVTwo`), `rankedRental` (`enabled`, `level`, `pickSeconds`), `combatLog` (`enabled`, `casual`, `wager`), `rankedLevelSync` (`enabled`, `level`, `healthPerSkillPoint`), `buffStash` (`enabled`, `modes`, `keepEffects`), `battle` (countdown, reconnect grace, heal-at-start, in-battle game mode, item blacklist, post-match teleport guard), rating/matchmaking (`elo`, MMR range), scoring `weights`, and `rewards` (amounts, quality ramp, daily caps, anti-farm).

The `battle.arenaItemBlacklist` blocks listed items from being used during a match (and for `itemBlacklistGraceSeconds` after). Entries are item ids (e.g. `minecraft:ender_pearl`) or item tags prefixed with `#`. The `battle.arenaEffectBlacklist` strips listed potion/mob effects from players every tick during a match — entries are effect ids (e.g. `galosphere:astral`). A delayed teleport (e.g. an ender pearl thrown right before the match ends) that would pull a player back into the arena is undone for `postMatchTeleportGuardSeconds` after the match.

## Placeholders (Placeholder API + HoloDisplays)

All placeholders use namespace `duels_ld`.

### Leaderboards
1. `%duels_ld:leaderboard_1v1_header%`
2. `%duels_ld:leaderboard_2v2_header%`
3. `%duels_ld:leaderboard_1v1 1%` ... `%duels_ld:leaderboard_1v1 10%`
4. `%duels_ld:leaderboard_2v2 1%` ... `%duels_ld:leaderboard_2v2 10%`

### Arena Status
1. `%duels_ld:arena_status_header%`
2. `%duels_ld:arena_status 1%` ... `%duels_ld:arena_status N%`
3. `%duels_ld:arena_status_all%` (multi-line)

### Queue Counts
1. `%duels_ld:queue_1v1%`
2. `%duels_ld:queue_2v2%`
3. `%duels_ld:queue_total%`

## Dependencies

1. **VectorLib** — required for the GUI screens; bundled inside the jar (jar-in-jar), nothing to install.
2. **Economy_LD** — optional; enables currency rewards.
3. **Eden_LD** — optional; provides parties for the 2v2 queue (without it, 2v2 is solo-queue only). Tournament mail rewards need Eden 1.3.165+ with Economy_LD.
4. **Candies_LD** — optional (0.1.2+); its candy hearts (AHP) are put aside with the other buffs in ranked fights.
5. **Arenas_LD** — optional; records fights for the combat log (needs the combat-session API).
6. **Placeholder API** — optional; enables the placeholders above (HoloDisplays suggested for holograms).

## Notes

1. Queue counts include pending matches (waiting for a free arena).
2. Cross-dimension teleports are deferred off the join event to avoid a chunk-manager crash on rejoin.
</content>
</invoke>
