# Plan: 1v1 single-elimination tournaments (Duels_LD 1.11.0 → 1.14.0)

> **Status 2026-12-13:**
> - All phases T1–T7 are shipped. 1.11.0–1.14.0 are committed and pushed (last: 46b876a).
> - 1.14.0 is staged on TEST, together with Eden 1.3.165, waiting for the restart.
> - None of it has been tested in game yet.
> - What came after the first plan is in **§9, Releases after 1.11.0**, at the end.

Source: LeDok's spec `~/Downloads/Task_Enhance_the_existing_duels_mod.txt` (passed on by the Eden_LD session on
2026-12-12). This plan maps it onto what Duels_LD and Eden_LD already have, lists what is new, and marks the decisions
that LeDok still has to make (**D1–D5**, at the end).

## 1. What already exists

| Spec item | Already there | Gap |
|---|---|---|
| Tournament kits | Eden rental picker (`EdenRentalApi.openPicker`, presets per level, recommended by class), used by ranked | Ban step, allowed-kit list per call (Eden side, §7) |
| Gear snapshot and restore | `EdenRentalApi.begin/end`: inventory, armor, offhand, Trinkets, cursor, crafting grid. Survives restarts; no drops or graves on death; rental items can't leave the player | Own-gear mode: durability and consumables restored after the match (new, §5) |
| Skill tree "OFF" | Rental `keep_skill_tree: false` resets and locks every Pufferfish tree, and gives it back at `end` | It is a global `rental.json` switch today; needs a per-call option (Eden side) |
| "No progression" HP | `RankedLevelSync`: max HP from the tree evened to a fixed level | Generalized as the tournament HP mode |
| Buffs and food effects | `DuelBuffs`: stashed with their remaining time, Candies AHP, given back at the end or at the next login | None |
| Position, game mode, HP, hunger | `PlayerBackup` + `DuelBackupStore` | Merge into the snapshot journal (§5) |
| Arenas, bounds, spawns, cleanup | `ArenaManager`, `ArenaCleanup` (summons, projectiles, items) | Arena lock + break timer per arena |
| Countdown freeze, silence | `DuelManager` countdown | None |
| Disconnect grace | `reconnectGraceMs` | Tournament setting: instant loss or 30 s |
| Combat log | `DuelCombatLog` through Arenas | One record per round, or per series (§6) |
| Ready check button | `EdenClickPrompts` (1.3.148+) with chat fallback | None |
| Moderation window | Eden Moderation hosts other mods' sections (Arenas does) | D2 |
| Audit log | Eden `StaffAudit` | D2 |
| Bracket canvas | VectorLib pan/zoom canvas, windows | The bracket screen itself |

The spec's list of systems to snapshot assumes a generic RPG. On Fallen Eden the real ones are:
- vanilla XP;
- the Pufferfish class tree (stats, plus spells through `skill_tree`/`mrpgc_skill_tree`);
- Spell Engine (spell books, cooldowns);
- effects, Candies AHP, HP and hunger;
- inventory and Trinkets.

There is no separate mana, stamina, bank or auction, and no pet system with state. Eden mail and Economy shops are
blocked through the "busy" lock. Mounts are vanilla and are dismounted.

## 2. Module layout (all in `net.ledok.duels_ld.tournament`)

```
tournament/
  Tournament.java            state, settings snapshot, bracket, participants, champion
  TournamentSettings.java    the §1 settings of the spec (codec), validated on save
  Bracket.java               rounds × slots, seeding, BYE fill + cascade, advance(), canRestart()
  Series.java                one pairing: status, score, round number, bans, picks, replays
  RoundController.java       one round of a series in the arena: prepare → ban → pick → countdown → fight → result
  ArenaPool.java             arena locks (atomic tryLock/unlock), break timers per arena
  AutoScheduler.java         ready-queue, break timers, pause/resume, manual-start override
  AdminActions.java          start/award/restart/disqualify + the two-step warning check (server-side)
  ReadyCheck.java            60 s Accept/Decline via EdenClickPrompts (chat fallback)
  TournamentStore.java       SavedData: tournaments + bracket + audit tail
  snapshot/
    SnapshotJournal.java     per-player records CAPTURED → IN_ARENA → RESTORING → RESTORED
    SnapshotSteps.java       the restore order of spec §5, each step idempotent
  net/ + client/             bracket sync payloads, BracketScreen, AdminMatchMenu, WarningDialog, SettingsTab
```

`DuelManager` stays the owner of a running fight. A tournament round runs as a normal `ActiveDuel` with a
`TournamentRound` context attached, so freeze, bounds, prevent-death, cleanup, combat log, buffs and level sync are
all reused. The difference is at the end of a round: if the series isn't decided, `DuelManager` hands control back to
`RoundController` instead of restoring the players.

## 3. State machines

**Tournament:** `DRAFT → REGISTRATION → SEEDED → RUNNING ⇄ PAUSED → FINISHED`, plus `CANCELLED` from any state.
- Closing registration with fewer than 2 players is refused.
- Auto-Mode pause only stops the scheduler. Series that are already running finish.

**Series (one pairing):**
```
WAITING (TBD) → PENDING → CONFIRMING (60 s) → [BANS → PICKS] → COUNTDOWN → FIGHTING (round N) → ROUND_RESULT
     ↑                                                                                        │
     └──────────── not decided: back to BANS/PICKS (or COUNTDOWN with bans off) ◄──────────────┘
ROUND_RESULT (decided) → COMPLETED.  BYE → COMPLETED at once.  Any state → COMPLETED by award/DQ (audited).
```
- Round end:
  - A kill ends the round.
  - On timeout, the higher HP % wins, then the higher damage dealt.
  - A full tie goes to overtime: 30 s with healing at −50%.
  - A double KO (both lethal in the same tick) is replayed, at most 2 times in a row; after that, damage dealt decides.

**Player snapshot record:** `CAPTURED → IN_ARENA → RESTORING → RESTORED`.
- The state is saved to disk before each step that changes the player.
- At login and at server start, every record that isn't `RESTORED` runs `SnapshotSteps` from the start. Every step is
  idempotent, so running it twice is safe.

## 4. Persistence (world SavedData `duels_ld/tournaments`, NBT via codecs)

```
tournament { id, state, settings{…}, created, opened_by, seed,
  participants [uuid, name, joined, withdrawn?],
  rounds [[ series { id "r2s3", a, b (uuid|BYE|TBD), status, score_a, score_b, round_no, winner,
                     rounds [{ bans_a, bans_b, pick_a, pick_b, winner, reason, combat_record }], arena } ]],
  champion, reward_given }
snapshot { uuid → { state, tournament, series, captured_at, backup(PlayerBackup), buffs(DuelBuffs entry),
                    rental_session, tree_locked, level_sync, xp{level, progress, total} } }
audit    { ts, admin, tournament, series, check (case 1–5), reason, action }   → also mirrored to D2's target
```

Inventory is not copied here. Eden's rental stash already holds it, as a player attachment that survives restarts, so
copying it would risk duplicates. For own-gear mode, see §5.

## 5. Snapshot and restore (spec §5)

**Capture** happens on ready-check accept, before anything changes:
1. Close menus (`closeContainer`).
2. Refuse if the player is dead, falling (`fallDistance > 3`), in lava or fire, or was hurt by a player in the last
   10 s. They are told why and can accept again inside the 60 s.
3. Dismount (vanilla mounts).
4. Write the `CAPTURED` record (position, game mode, vitals, XP).
5. Then: `DuelBuffs.suspend`, rental `begin` (kits) or the own-gear durability map, tree lock, and level sync. Then
   set `IN_ARENA`.

**Isolation (`TOURNAMENT_LOCKED`):**
- Eden's busy lock covers mail, shop, trades and parties.
- The rental rules cover drops, pickups and containers.
- New: XP gain is frozen with a mixin on `giveExperiencePoints`/`giveExperienceLevels` while locked, and
  Pufferfish point and experience changes are refused through its events.

**Restore**, in the spec's order:
1. Arena cleanup and tournament effects removed.
2. Rental `end` (kit off, own items back), tree unlocked, level-sync modifier removed.
3. XP set back.
4. Tree: Eden gives it back at `end`.
5. Inventory: done by step 2's rental `end`.
6. Attributes recompute on their own (vanilla); wait 3 ticks.
7. HP, hunger, buffs, AHP: `DuelBuffs.restore` + `applyVitals`, via `EdenRentalApi.end(player, health)`. This also
   fixes review finding 64.
8. Teleport, safe-spot check (`DismountHelper`/heightmap fallback, then spawn), `RESTORED`.

**Own-gear mode:** the spec wants durability and used consumables given back.
- Safest way, which I recommend: use the same rental stash, but the "kit" is a copy of the player's own items. The
  originals stay in the stash and the copies are marked as rental items, so whatever happens to the copies, the
  originals come back untouched.
- This needs Eden's `begin(player, session, Consumer)` with a giver that copies the stash. That works today if Eden
  exposes the stashed stacks, or Duels copies them before `begin`.

**Cooldowns:** Spell Engine cooldowns are reset at round start. The pre-match cooldowns are not restored, because
they would have run out anyway in a match of 3+ minutes. The spec's "paused timers" for buffs is what `DuelBuffs`
already does.

## 6. Match flow details

- **Ready check:**
  - An `EdenClickPrompts` ACCEPT (PRIMARY) and DECLINE (DANGER) button, plus a chat line with click links.
  - 60 s timer.
  - One side doesn't accept: technical loss. Neither accepts: double DQ, the slot becomes BYE, and staff are told.
- **Bans:**
  - Both players ban at the same time, blind, in a picker ban step (Eden).
  - `bans_per_player × 2 ≤ kits − 1` is checked when settings are saved.
  - The same ban twice counts once. A timeout skips the ban.
- **Picks:** blind. Eden's picker is per player, so picks are private already; Duels reveals both at the countdown. A
  timeout gives a random allowed kit.
- **Kit level:**
  - "No progression": the tournament level (default 25) and fixed HP from config.
  - "Own progression": the kit at the level folder that matches or is below the player's level.
- **Combat log:** one record per round, linked from the series in the bracket. A per-series record would need Arenas
  to support sessions that pause between rounds.
- **Disconnect:** "instant" means a technical loss of the series at once; "30 s" uses the existing grace. A win
  already decided stands, and the restore happens at the next login.
- **Finals:** global announcement, the final bracket stays readable, and an optional reward (Kits_LD kit or command)
  given through Eden mail when the champion is offline. *Superseded:* places 1–4 and their rewards (coins and items by
  Eden mail, plus commands) are in §9, 1.13.0 and 1.14.0.

## 7. What Eden_LD would add (one Eden release)

1. **Picker:**
   - `PickerRequest.allowed` (the preset list for this call).
   - A ban mode: same screen, "Ban N" title, returns a list; no spells.
   - `keepSkillTree` per `begin` call (overrides `rental.json`).
2. **Moderation:** a host hook for a Duels "Tournaments" section, if D2 = Moderation.
3. **StaffAudit:** `StaffAudit.record(…)` from other mods, if D2 = Eden's log.

## 8. Phases (each one is testable on its own)

**Status 2026-12-12 (late):** T7 admin panel built (Eden 1.3.162 Moderation section + staff log). T5 (Auto-Mode, arena reservations, breaks) and T6 (bracket screen, staff menu, double warnings) built too. T1 + T3 built (1.11.0, uncommitted, unit tests pass, NOT tested in game: no free RAM). T4
(bans/picks) came in early with Eden 1.3.159. T2 is partial: crash recovery uses the existing stores (DuelBackupStore,
DuelBuffs, Eden rental stash, transient level sync). Still open:
- the journal's state field;
- own-gear copies (D3) are built in Duels; they wait for Eden's `beginOwnCopy`.
(The XP freeze and the Spell Engine cooldown reset were built on 2026-12-13.)

| Phase | What | Test |
|---|---|---|
| T1 | Settings + validation, tournament store, registration commands, bracket generator with BYE + cascade (unit tests) | Unit tests, `/duel tournament …` |
| T2 | SnapshotJournal + restore steps + crash recovery + lock (XP/tree) | Dev: kill the server mid-round, log in again |
| T3 | Series/round controller: ready check, Bo1/3/5, timeout rules, overtime, double KO, disconnect | 2 dev clients |
| T4 | Bans/blind picks (needs Eden §7.1) | 2 dev clients |
| T5 | ArenaPool + AutoScheduler + breaks + manual override | 4 fake players (bots) + 2 clients |
| T6 | Bracket screen (read-only for players), admin menu, two-step warnings, audit | Dev client |
| T7 | Settings tab (D2 place), finals, reward, docs, lang en_us + uk_ua | TEST server with LeDok |

## Decisions

**LeDok 2026-12-12:** D1 = yes (tree reset+locked, fixed-level HP, kit gear/spells, XP frozen). D2 = Eden Moderation +
StaffAudit. D5 = early slice T1–T3 first (manual starts, commands, no bans, no bracket screen). **LeDok 2026-12-13:** D3 =
copies (each round fresh copies of own gear via Eden `beginOwnCopy`), D4 = one combat record per round.


- **D1, "No progression at all":** on Fallen Eden that would be: tree reset and locked, HP from the tournament level
  (`RankedLevelSync`), and the kit's own gear and spells. Vanilla XP level isn't a combat stat here, so it is only
  frozen. Is that the meaning you want?
- **D2, where admins work:**
  - Settings and audit in Eden's Moderation window, using Eden's StaffAudit (recommended: one place for staff); or
  - Duels' own admin screen and its own log.
  - The bracket with admin actions is Duels' own screen either way.
- **D3, own-gear mode:** the copy-in-stash approach from §5 (recommended), or snapshot-and-overwrite of the real items
  (simpler, but a crash in the middle can duplicate or lose items).
- **D4, combat log:** one record per round (works now), or one per series (needs Arenas work).
- **D5, version:** a new 1.11.0 with all phases before TEST, or ship T1–T3 first (manual matches, no bans, no bracket
  screen) so you can try it early.

## Bracket screen look (LeDok's reference picture, relayed by MCP eden 2026-12-12)

- **Layout:** single elimination, one column per round, left to right (quarterfinals → semifinals → final). Each match
  box is centered vertically between its two feeder matches; the final is centered.
- **Match box:**
  - a dark grey rectangle with a subtle border;
  - two rows, one name per row, in red text;
  - a darker narrow cell at the right of each row for the score or result;
  - the winner is marked with a check.
- **Connectors:** thin light-grey elbow lines join each pair of matches to their next-round box; the final is fed by
  two long horizontal lines.
- **Empty bracket:** every slot is drawn before the players are known (empty rows).
- **Background:** near-black (#111-ish).
- **Spec §3 extras on top:**
  - status label and kit icon in a running match;
  - pan/zoom and a "My Match" button;
  - Auto-Mode header with the break timer;
  - staff click menu.

## 9. Releases after 1.11.0

### 1.12.0: hub cards, damage, minimum players, weekly schedule (59ffc59)

- **Hub event cards:** `EdenEventsApi` (Eden 1.3.163).
  - Activities shows each tournament with Register / Leave / Ready / Bracket.
  - Home shows "registration open" and "your match is ready".
- **Settings:**
  - `damageMultiplier`, applied in `LivingEntity.hurt` while in a tournament duel;
  - `minPlayers`.
- **Weekly schedule:** `config/duels_ld/tournament_schedule.json` holds the zone and entries.
  - Each entry has: id, enabled, name, day, time, registrationHours, and settings (only what differs from
    `tournament.json`).
  - `TournamentAuto` opens registration N hours before the start and makes each occurrence once.
  - At the start, the bracket is drawn if at least max(2, minPlayers) registered players are online; offline entrants
    are dropped.
  - Otherwise the start is postponed 15 min once, then the tournament is cancelled. Offline entrants hear about it at
    their next login.

### 1.13.0: places 1–4, several tournaments, schedule GUI, registration notices (75ba725)

**3rd and 4th place.** LeDok, 2026-12-13: "rounds, tie → match". Setting `thirdPlace`:
- **`rounds_then_match`** (default): the two semifinal losers are ranked by their round record over the main bracket,
  meaning rounds won minus lost, then rounds won. BYEs, forfeits, awards and the 3rd-place match count no rounds. Only a
  tie opens the 3rd-place match `p3`, which can run alongside the final.
- **`rounds`:** never a match. A full tie is a shared 3rd.
- **`match`:** always a match.
- **Walkover:** a disqualified or withdrawn semifinal loser leaves the other one 3rd.
- **The finish** waits until 3rd place is settled.
- **Code:** `Placings` and `Bracket.third`/`roundsWithThird()`. Reopening a semifinal drops `p3`, and is refused once
  `p3` has started.
- **Results:** chat lists places 1–4 with records ("3rd: Bob (7–3 rounds)") and how 3rd was decided. The staff log
  gets `tournament.result`.
- **Bracket screen:** the `p3` box sits under the final, there is a record per side, and a Results panel shows at the
  end.
- **Rewards:** per-place reward commands `rewardCommand2/3/4`. A shared 3rd gives both players 3rd's. Offline players
  get theirs at login.

**Several tournaments at once.** LeDok: one tournament per player.
- **The rule:** a player can be in only one tournament that isn't over (`EntryRule`). Semifinalists stay "in" until
  the end, because `p3` may still need them.
- **Runtime keys** are `SeriesKey` = `"<tournament>/<series>"`.
- **Arena reservations and breaks** stay keyed by arena, so they are global across tournaments.
- **Commands:**
  - Staff: `/duel tournament <id> <action>`; without an id, only when one tournament is open. `list` shows them.
  - Players: `join [id]`, `bracket [id]`.
- **Screens:** the panel has a tournament picker and [New]; the bracket screen has a switcher. Payloads carry the
  tournament id as a trailing field, so old clients still work.
- **Schedule:** entries no longer wait for other tournaments to end.

**Moderation panel.**
- **Arena picker:** a searchable drop-down with chips. Missing or not-ready arenas show as red chips. Empty means all
  1v1-ready arenas.
- **Schedule tab:** LeDok wants everything editable in the GUI.
  - Time zone, add, enable, edit, delete.
  - Each entry has the full settings form, and entries with problems can't be enabled.
  - `TournamentSchedule` saves the file itself and keeps only the settings that differ from the defaults.
  - Edits are logged as `tournament.schedule`.

**Registration notices.** LeDok chose all four options.
- **`registrationMinutes`:** 0 means staff close registration by hand. Otherwise the bracket is drawn at the end with
  the same minimum, postpone and cancel rules as the schedule.
- **Who gets the notices:** players who aren't in any tournament.
- **When:** when registration opens, at 60/15/5 minutes before it ends (saved in `remindersSent`), and about 5 s
  after login.
- **What:** a chat line with [Join] and the time left, plus a Duels toast (`TournamentToastPayload`, its own
  `SystemToastId` and a bell). Eden has no server toast API.

### 1.14.0: rewards by Eden mail (46b876a)

LeDok: "coins plus items set in the panel"; the commands stay as an extra.
- **Settings:** `rewardCoins1..4` (LC) and `rewardItems1..4`.
  - Items are kept with all their data (stored as JSON text through `ItemStack.CODEC`), up to 27 per place.
  - This works for tournaments and schedule entries.
- **Panel:** a coins field per place, item chips, [+ Held item] (copies the main hand), and [Clear].
  - The command is `/duel tournament [id] rewarditem <1-4> add|clear`.
- **Delivery:** `EdenMailApi.sendReward` (Eden 1.3.165), called by reflection.
  - One mail per placed player; a shared 3rd gets place 3's reward.
  - The mail text uses lang keys `duels_ld.tournament.mail.*`; its note is `duels_ld:tournament <id> place <n>`.
  - Successful sends are saved in `mailed`, and a guard blocks a second send while one is in flight.
- **When mail can't be sent:** the reward stays pending and is retried at login and every 5 min. One warning goes to
  the staff log as `tournament.mail_pending`.
- **Known gap:** a crash between Eden sending a mail and `mailed` being saved could send it again.

### 1.15.0: staff entrant list with kick

LeDok's request of 2026-12-13 (`docs/REQUEST-entrant-list-kick.md`): he was signed up by accident in the first live
tournament, and staff had no way to remove an entrant during registration.
- **Server:** `TournamentManager.kick(srv, admin, t, uuid, reason, block)`, which works for offline players too.
  - DRAFT/REGISTRATION: the entry is removed, as with `leave`.
  - RUNNING/PAUSED: the player is withdrawn, and a live series is stopped and forfeited, as with `dq`.
  - Over: refused. A player who is already out can only be blocked.
- **Block list:** `Tournament.banned` (name, by, reason, time). `join` and `fillSlot` refuse blocked players, and
  registration notices and the hub card's Register skip them. `unblock` removes them from it.
- **Notices:** an online player hears about the removal at once. An offline one gets `Tournament.kickNotices` (saved),
  delivered in the delayed login step.
- **Audit:** `kick <name> [(blocked)]`, `block`, `unblock` go to the tournament audit and the Eden staff log
  (`tournament.kick|block|unblock`, with the player as target).
- **Command:** `/duel tournament [id] kick <player> [block] [reason]` and `unblock <player>`. Suggestions are entrant
  names (offline included) or blocked names.
- **Panel:** a new Players tab and the header summary "N players · M online".
  - Each row has an online dot, the name, a status badge and [Remove], or [Block] for players already out.
  - Remove opens a confirm with a reason field and a "Don't let them rejoin" toggle.
  - Blocked players are listed below with [Unblock].
- **Pure rules:** `KickRule`, with `KickRuleTest` (7 tests).

### 1.16.0: tournaments rent arenas

LeDok, 2026-12-13: while a tournament runs, other players can't start duels on its arenas.
- **Which arenas:** the tournament's arena list when staff picked one. With an empty list, it rents `activeArenas`
  ready 1v1 arenas (idle ones first), and `activeArenas` is now editable in manual mode too.
- **When:** from the draw to the finish or cancel (`Tournament.rentedArenas`, saved).
  - A normal duel already on a rented arena at the draw finishes first; the tournament waits for it.
  - Changing `arenas` or `activeArenas` while it runs re-rents.
- **Effect:** normal duels, wagers and matchmaking skip rented arenas (`ArenaManager.pickArena`). The tournament plays
  only on its own rented arenas. Two tournaments never rent the same arena.
- **Announcement:** chat names the rented arenas at the draw.

### 1.17.0: BYE display, spectators, carry-over bans, spell book icons

LeDok's decisions of 2026-12-13, after the first live 10-player tournament on 1.14.0.
- **BYE pairings** (bracket screen): no score, no record, status "Bye" in dim gray. The ✓ for who goes on stays.
- **Spectators** (`TournamentSpectate`, pure box math in `SpectateBounds`):
  - Anyone who isn't busy may watch: `watch <match> [id]`, the bracket menu, or [Watch] in the start broadcast.
  - Vanilla spectator mode at the arena's middle, 6 blocks over the spawn height.
  - Pulled back inside when 2+ blocks outside the bounds. The camera resets when the entity it follows leaves them.
  - The saved spot is a JSON file per player, restored on unwatch, at the match end (checked every 10 ticks), at
    SERVER_STOPPING, or 20 ticks after login (never inside JOIN). An unsafe spot is still restored as saved.
  - Busy reason `duels_ld:watching` (BusyLib) blocks queues, wagers and other mods' activities. Tournament checks
    ignore it, and `SeriesRunner.launch` restores a watcher before their own match starts.
  - The post-match arena guard skips watchers. Arena bounds penalties and cleanup only ever touched fighters and
    non-players.
  - Counts: `BracketView.Match.spectators`, shown in the match tooltip. The admin panel has no match list, so it
    shows none.
- **Carry-over bans** (`bansCarryOver`, default on; `BanRule`):
  - `run.banned` lives for the whole series (one `TournamentRound` per series), and the ban picker gets the allowed
    list.
  - Bans per player this round = min(bansPerPlayer, floor((allowed − 3) / 2)). At 0 the ban phase is skipped, with a
    chat line.
  - The reveal line adds the locked list. `RoundRecord.bansA/B` keep this round's own bans.
- **Kit icon** = the spell book (`SpellBooks`):
  - Spell Engine's `TrinketsCompat.getEquippedStacks(Player)`, by reflection, filtered by the item tag
    `spell_engine:spell_books`. Then a book in the inventory, then the main hand. Eden presets have no icon.
  - Sent as stack JSON in `Side.kitIconStack` (the old `kitIcon` id stays), and refreshed 2 s after the lend, once
    Eden has put the spells in.

### Open / ideas

- **In-game test** of 1.11–1.14 on TEST with LeDok: two players, hub cards, own-gear copies, XP freeze, cooldown
  reset, 3rd-place match, mail rewards.
- **Odd sizes:** 9 players means a 16-slot bracket where round 1 has one real match and 7 BYEs. A fairer format (a
  group stage, or a lucky loser) would be a separate feature, if LeDok wants it.
- **Pre-start reminders** for registered players (before the first match), if wanted.
