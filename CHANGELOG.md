# Changelog

## 1.17.5: audit fixes (Critical + High, AUDIT.md)

- **C-1 (wager stakes paid twice):** cancelling a listing during its ready check or arena wait now also drops the
  ready check, the arena-queue place and the busy marks, and every later step (ready check end, both ready, arena start)
  first checks that the listing is still waiting for that fight. Cancelling during the ready check counts as declining
  it (same penalty as before for declining).
- **H-1 (staff reach console rights):** reward commands need `duels_ld.tournament.reward_commands` (else op 4); coin and
  item rewards need `duels_ld.tournament.rewards` (else op 4), in the panel, the schedule and `/duel tournament set` /
  `rewarditem`. From a non-player source only op-4 sources (the console) may set them. Every reward edit goes to the
  Eden staff log.
- **H-2 (player name in reward commands):** a name that isn't `[A-Za-z0-9_]{1,16}` never goes into a command: the
  command is skipped and a `tournament.reward_skipped` staff-log line asks staff to give it by hand. New placeholder
  `{uuid}`.
- **H-3 (two wager fights at once):** a challenger who is in a ready check, an arena wait, the stake screen or dead
  can't be accepted; when the arena comes free, a fighter now busy elsewhere sends the listing back to open (offer
  kept, no penalty) instead of starting a second fight.
- **H-4 (wager items lost on the death screen):** refunds and winnings never go into a dead or leaving player's
  inventory; they go by mail.
- **H-5 (spectator teleport):** fighters eliminated from a 2v2 can only use the spectator teleport to reach a living
  teammate, and the leash now pulls them back across dimensions (tournament watchers were fixed in 1.17.3).

## 1.17.4: two arenas by default

- `activeArenas` defaults to **2** (was 1): new tournaments and new schedule entries run two matches at once in
  Auto-Mode and, with no arena list, rent 2 arenas. With only one ready arena they use that one (renting and Auto-Mode
  already take only the arenas that exist), so nothing breaks on a server with a single arena.
- Tournaments and schedule entries saved before keep the value they were saved with (usually 1); change it in the
  panel's settings.
- A server that already has `config/duels_ld/tournament.json` keeps its saved defaults (`"activeArenas": 1`): set it to
  2 there, or set 2 on a tournament in the panel and press "Save as defaults".

## 1.17.3: watchers can't teleport with the spectator hotbar

- **Fix:** a tournament watcher could use the vanilla spectator hotbar ("Teleport to Player") to jump to any player,
  in any dimension, for about 1 tick (1/20 s) before the leash pulled them back. That leaked the target's position
  and chunks. The teleport request is now handled before vanilla: a target inside the watched arena (the fighters)
  becomes the watcher's camera, anyone else is refused with a message. Nobody is moved.
- Same rule as Arenas_LD's downed spectators (mixin on `handleTeleportToEntityPacket` after
  `ensureRunningOnSameThread`); each mod only acts for its own players, so the two don't clash.

## 1.17.2: Eden 1.3.170 API changes

- **Partly delivered reward mail:** Eden 1.3.170 answers `EdenMailApi.PARTIAL` (-2) when some parts of a split reward
  arrived and a later one failed. Duels now counts that reward as mailed (so the parts that arrived are never sent
  twice), writes a `tournament.mail_partial` staff-log line plus a console warning, and tells the player that staff
  will send the rest. Before, -2 would have been retried and resent the parts that already arrived.
- **Staff log:** uses Eden 1.3.170's `EdenModerationApi.audit("duels_ld", ...)`; older Eden keeps the old 5-argument
  call. Actions show as `duels_ld:tournament.*`; the Staff log's `tournament` filter is unchanged.
- Built against Eden 1.3.170 (works with older Eden as before).

## 1.17.1: tournament matches end for listeners (Eden audit H-1)

- **Fix:** a tournament series never fired `DuelsApi.fireMatchEnd`, so Eden kept both players "in a match" until the
  next restart. That made them IGNORE everyone else in PvP, kept the two of them ENEMIES, and disabled the hub queue
  buttons. This has been wrong since 1.11.0.
  - Every tournament series end now fires it as a draw, so nobody is credited; the bracket records the result.
  - The server-stop path fires it too, for 1v1, 2v2 and tournaments.
  - The only listener is Eden's `DuelsIntegration`, which just clears its match state. Arenas, the combat log, ratings
    and stats don't listen, so nothing is credited twice.
- **Reconnect windows are capped at 1800 s (30 min):** tournament `reconnectSeconds` (validation 5–1800), and matchmaking
  `battle.reconnectGraceSeconds` and wager `fightReconnectSeconds` (clamped). Eden 1.3.169 drops an "in a match" mark
  for a player who rejoins after more than 30 min away, so the two must agree. LeDok chose option (a), 2026-12-14.
- **Hub event cards** are no longer marked dirty for every action (opening the bracket, or a successful
  register/leave, which already refreshes when it saves). Only a refused action refreshes, because the card was out of
  date.

## 1.17.0: BYE display, spectators, carry-over bans, spell book icons (not tested in game)

LeDok's decisions of 2026-12-13, after the first live 10-player tournament.
- **BYE pairings** on the bracket screen show no score and no round record. Their status reads "Bye" in dim gray
  instead of "Completed". The ✓ for the player who goes on stays.
- **Watching matches:** anyone who isn't busy can watch a running tournament match in vanilla spectator mode.
  - **How:** `/duel tournament watch <match> [id]`, [Watch] in the bracket screen's match menu (players click a
    running match; staff get it in their menu), or [Watch] in the "match has begun" chat line.
  - **Refused** in a duel, a queue, your own ready check, an Arenas run or another BusyLib activity, while dead or
    while riding.
  - **In the arena:** you arrive above its middle (6 blocks over the spawn height). Drifting 2+ blocks outside the
    bounds pulls you back. Following an entity outside the bounds resets the camera.
  - **Back:** with `/duel tournament unwatch`, [Leave] in chat, or automatically when the match ends. You return to
    your saved spot and game mode, even if that spot is unsafe now.
  - **Saved spot:** a JSON file per player under `<world>/data/duels_ld/spectators/`. It is also restored at server
    stop, and 1 s after your next login if you left or the server crashed while you were watching.
  - **While watching** you are busy (BusyLib `duels_ld:watching`): no queue, wager or other activity, and joining a
    tournament is refused. Your own tournament match takes you out of watching first.
  - The post-match arena guard leaves watchers alone. Fighters can't see spectators (vanilla).
  - The bracket's match tooltip shows how many are watching.
- **Carry-over bans** (`bansCarryOver`, on by default, in the panel's Bans group):
  - Every ban stays for the rest of the series, for both players. The ban picker doesn't offer kits banned before.
  - At least 3 kits always stay. Bans per player this round = min(bansPerPlayer, floor((kits left − 3) / 2)).
  - At 0 the ban phase is skipped with "No bans this round: only N kits left."
  - The reveal line shows this round's bans and the kits locked for the series. Off: bans reset every round, as
    before.
- **Kit icon** on the bracket: the fighter's spell book instead of the main-hand item (it showed a potion). Order:
  the book worn in the Trinkets slot, then a book in the inventory, then the main hand.
  - The stack is sent with its components, so the right book is drawn; older clients still get the item id.
  - Refreshed 2 s after the kits are lent.
- **Tests:** `BansAndSpectateTest` (5) covers the ban count, carry-over versus per round, and the spectator box.

## 1.16.0: tournaments rent arenas (not tested in game)

LeDok, 2026-12-13: while a tournament runs, other players can't start duels on its arenas.
- **Which arenas:** the tournament's arena list when staff picked one. With an empty list, it rents `activeArenas`
  ready 1v1 arenas (idle ones first), and `activeArenas` is now editable in manual mode too.
- **When:** from the draw to the finish or cancel (`Tournament.rentedArenas`, saved).
  - A normal duel already on a rented arena at the draw finishes first; the tournament waits for it.
  - Changing `arenas` or `activeArenas` while it runs re-rents.
- **Effect:** normal duels, wagers and matchmaking skip rented arenas (`ArenaManager.pickArena`). The tournament plays
  only on its own rented arenas. Two tournaments never rent the same arena.
- **Announcement:** chat names the rented arenas at the draw.

## 1.15.0: staff entrant list with kick (not tested in game)

LeDok's request of 2026-12-13: staff couldn't remove a player from a tournament during registration.
- **Kick:** `/duel tournament [id] kick <player> [block] [reason]`, staff only. It works for offline players too: the
  player is picked by entrant name, and suggestions list the entrants.
  - In a draft or during registration, the sign-up is removed (as with `leave`).
  - After registration closed, the player is withdrawn with a technical loss of the current pairing (as with `dq`).
    A match in progress is stopped first.
  - A finished or cancelled tournament refuses it. A player who is already out can only be blocked.
  - Without an id, the command uses the open tournament that lists that name.
- **Block:** `block` keeps the player from joining that tournament again. `join` refuses with a message, staff can't
  put them into an empty slot, and they get no registration notices or Register button for it.
  - `/duel tournament [id] unblock <player>` lifts it.
  - The block list is saved with the tournament; older saves load with an empty list.
- **The player is told** "You were removed from tournament …", plus the reason if one was given. Online players see
  it at once; offline players about 5 s after their next login (kept in the save until then).
- **Audit:** each kick, block and unblock goes to the tournament's audit list and Eden's staff log
  (`tournament.kick`, `tournament.block`, `tournament.unblock`, with the player as target).
- **Admin panel, new Players tab:** a scrollable list of every entrant, with no 30-name cap.
  - Each row has an online/offline dot, the name, a status ("withdrawn", "out", "in match") and [Remove].
  - [Remove] opens a confirm with an optional reason and a "Don't let them rejoin" toggle, off by default.
  - Players already out get [Block] instead.
  - Blocked players are listed below with who blocked them, when and why, and [Unblock].
  - The header shows "8 players · 6 online" in place of the old name tooltip.
- **Tests:** `KickRuleTest` (7) covers the state rules, the block list, saved defaults, notices and row status.

## 1.14.0: tournament rewards by Eden mail (not tested in game)

LeDok's decision, 2026-12-13: "coins plus items set in the panel". Reward commands stay as an extra and run as before.
- **Per-place rewards:**
  - `rewardCoins1..4`: LC, 0 to 10,000,000.
  - `rewardItems1..4`: up to 27 item stacks per place. They keep their full components and are stored as JSON
    (`ItemStack.CODEC` with registry access).
  - They work in a tournament's settings and in schedule entries; `tournament_schedule.json` keeps them as arrays
    when they differ from the defaults.
  - Items aren't text settings, so `set` and `settings` leave them out.
  - Coins and items can still change while a tournament runs; changes go to the audit list.
- **Admin panel, Rewards group:** for each place, a coins field and then an items row.
  - The items row shows "Items n/27", a [+ Held item] button and a [Clear] button.
  - Each item is a chip with its icon and count. The tooltip is the item's own; a click removes the item.
  - [+ Held item] adds a copy of the staff member's main-hand stack. Nothing is taken from them.
  - A note shows while Eden mail is unavailable.
- **Command:** `/duel tournament [id] rewarditem <1-4> add|clear` (add takes the held item).
- **Delivery at the finish:** each placed player whose place has coins or items gets one Eden reward mail (Eden
  1.3.165+ with Economy_LD).
  - The mail works online or offline.
  - The sender is the tournament name, and the title and body are Duels lang keys (`duels_ld.tournament.mail.*`).
  - The staff mail log note is `duels_ld:tournament <id> place <n>`.
  - A shared 3rd gets place 3's rewards for both players.
  - Once Eden returns a mail id, the player is marked mailed on the tournament (saved), and an online player gets a
    chat line.
- **Pending rewards:** when Eden or Economy is missing, or the mail id is -1, the reward stays pending.
  - It is retried at the player's login (about 5 s after joining) and every 5 minutes while they are online.
  - Each run writes one console warning and one Eden staff-log entry (`tournament.mail_pending`).
  - An in-flight guard means no reward is sent twice at once. A send that never answers is retried after 10 minutes.
- Calls Eden's mail API only through `EdenBridge`, behind a class check, so Duels still runs with no Eden or an older
  one. Compiles against Eden 1.3.165 (`libs/`; 1.3.164 moved to `libs/old/`).
- Old saves load with no coins, no items and nobody mailed.
- Unit tests: `RewardMailTest` (6: shared 3rd, place 4, mailed/pending, no reward, duplicates, settings).

## 1.13.0: places 1–4, per-place rewards, arena picker, schedule in the GUI, several tournaments at once, registration notices (not tested in game)

LeDok's decisions, 2026-12-13:
- **3rd and 4th place** (setting `thirdPlace`, default `rounds_then_match`):
  - The two semifinal losers are ranked by their round record over the whole tournament: rounds won minus rounds
    lost, then rounds won. BYEs, forfeits and staff awards count no rounds.
  - The one ahead is 3rd at once. Only a tie plays a 3rd-place match (`p3`, Bo as set, kits and own-gear copies like any
    match). It can run alongside the final, and Auto-Mode starts it too.
  - `rounds`: never a match; a full tie is a shared 3rd. `match`: always a match.
  - A semifinal loser who is disqualified or withdrew leaves the other 3rd by walkover.
  - The tournament finishes only after the 3rd place is settled.
- **Results:** at the finish, chat lists places 1–4 with each player's rounds won–lost and how 3rd was decided, plus
  the [Bracket] button. The Eden staff log gets a `tournament.result` line.
- **Rewards per place:** `rewardCommand2`, `rewardCommand3` and `rewardCommand4` join `rewardCommand`; a shared 3rd
  gives 3rd's to both. Offline players get theirs at their next login. Paying by Eden mail is planned for later.
- **Bracket screen:**
  - the 3rd-place box under the final;
  - each player's round record ("7–3");
  - a Results panel once the tournament is finished.
- **Admin panel:**
  - **Arena picker:** a searchable drop-down with chips replaces the comma list. Arenas that are missing or not ready
    show as red chips.
  - **Schedule tab:** add, edit, enable and delete weekly tournaments, with the full settings form. The schedule is
    saved to `tournament_schedule.json`, and only settings that differ from the defaults are kept.
  - Schedule edits go to Eden's staff log as `tournament.schedule`.
- **Several tournaments at once**, each with its own settings:
  - A player is in only one tournament that isn't finished. Joining a second one is refused, and the message names the
    first. The block lasts until the player has left it, been knocked out, or it has ended. Semifinalists stay in until
    the end, because the 3rd-place match may still be played. Staff `assign` follows the same rule.
  - Runtime state is keyed by tournament + series (`t3/r1s1`): ready checks, arena reservations, live kits on the
    bracket and ready timers. Arena reservations and breaks stay global, so an arena used by one tournament is not
    free for the others. Each tournament counts its own `activeArenas`.
  - The schedule opens registration even when other tournaments are open. Each occurrence is still made once. The
    start, postpone and cancel check runs for every tournament in registration that has a start time.
  - Hub: one event card per open tournament. A player who is in another tournament sees "you are in …" instead of
    Register.
  - Broadcasts name the tournament with the match ("Saturday Cup r1s1"). [Bracket] and [Join] buttons carry the
    tournament id.
- **Commands:**
  - `/duel tournament join [id]`: with no id it joins the only tournament in registration. If there are several, it
    lists them with [Join] buttons.
  - `leave` leaves the player's own tournament.
  - `bracket [id]` and `chat [id]` show the player's own tournament, else the newest.
  - Staff put the id first: `/duel tournament t3 open|close|cancel|pause|resume|settings|set|start|award|restart|dq`.
    Without an id these still work when exactly one tournament is open. `dq <player>` without an id uses the
    player's own tournament.
  - `/duel tournament list` shows the open tournaments. Ids are suggested.
- **Admin panel:**
  - A tournament picker at the top, with a [New] button that creates another draft.
  - The choice is kept per staff member on the server.
  - Every action carries the tournament id: a new trailing field in the action payload. Older clients still work and
    act on the tournament their panel shows.
- **Bracket screen:** with two or more open tournaments, a switcher in the header. Watchers are per tournament.
  Opened without an id, it shows the player's own tournament, else the newest.
- **`registrationMinutes`** (0 = staff close by hand; max 10080): when staff open registration, it ends that many
  minutes later. Then the scheduled start, postpone and cancel rules apply. Scheduled tournaments keep their own start.
  In the panel it sits in Format. It is locked for scheduled tournaments and once registration is open.
- **Registration notices** go to every online player who isn't in a tournament:
  - when registration opens: a chat line with the time left ("ends in 2 h 15 min") and [Join], plus a toast with a
    bell (its own toast slot, new payload `tournament_toast`). Players already in a tournament get the plain
    announcement, without [Join];
  - reminders 60, 15 and 5 minutes before the end. Only reminders still ahead when registration opened are sent. Sent
    reminders are saved (`remindersSent`), so a restart doesn't repeat them;
  - about 5 s after login, once per open registration.
- Saves from before keep loading; the new fields default.
- Unit tests: `PlacingsTest` (7), `MultiTournamentTest` (8: the one-tournament rule, series keys, reminder times,
  time text, `registrationMinutes`).

## 1.12.0: hub event cards, damage multiplier, minimum players, scheduled tournaments (not tested in game)

LeDok's requests, relayed by Eden_LD on 2026-12-13:
- **Hub event cards** (Eden 1.3.163+, `EdenEventsApi`, source `duels_ld`):
  - The open or running tournament is a card in Activities, with Register / Leave / Ready / Decline / Bracket. Its
    status line shows the state, the viewer's match, Bo, level, the damage multiplier and own gear.
  - Scheduled tournaments are shown up to 7 days before registration opens.
  - Home cards: registration open (button Register), your match's ready check (Ready), and your match next in
    Auto-Mode (Bracket).
- **`damageMultiplier`** (1.0): all damage between the two fighters of a tournament match, including from their
  projectiles and summons, is multiplied by it. It is shown on the card and in the admin panel.
- **`minPlayers`** (0 = none): close refuses with fewer entrants.
- **Scheduled tournaments** from `config/duels_ld/tournament_schedule.json`:
  - Weekly day and time in a zone (Europe/Kyiv); registration opens `registrationHours` before; the entry carries its
    own settings.
  - At the start time the bracket is drawn if at least `minPlayers` registered players are online. Offline entrants
    are left out of the draw.
  - Too few: postponed 15 min once, then cancelled, and the registered players are told (offline ones at login).
- Compiles against Eden 1.3.164. Every Eden feature is still optional.

## 1.11.0: tournaments (T1–T3, T5–T7), not tested in game yet

### Auto-Mode and the bracket screen (T5, T6)

- **Auto-Mode** (`launchMode auto`):
  - The server starts the ready checks of pending matches itself: lowest round first, top to bottom, skipping players
    busy elsewhere, up to `activeArenas` at once.
  - After each match its arena rests for `breakSeconds` (60), and chat names the next pairing.
  - Staff can still start any match by hand. That takes a resting arena if needed and cancels its break.
  - `/duel tournament pause|resume`. It keeps running with no staff online.
  - `launchMode`, `breakSeconds`, `activeArenas` and `arenas` can be changed while the tournament runs.
- **Arena lock:** an arena is reserved when the ready check starts and taken when the match starts, both on the
  server thread.
- **Bracket screen** (`client/BracketScreen`, opened by `/duel tournament bracket`; `… chat` gives the chat view):
  - dark single-elimination tree, with each match centered between its feeders and elbow lines between rounds;
  - each match shows red names, score cells, a ✓ for the winner, its status ("Confirmation (Ns)", "In Progress
    (Round X)", …) and kit icons during a fight;
  - pan, zoom, My Match and Reset view;
  - a header with the Auto-Mode state, break timers and Pause/Resume;
  - live updates while it is open (`BracketSyncPayload` / `BracketViewPayload`).
- **Staff menu** on a match: Start, Award A/B, Restart (locked once the winner has started the next match) and
  Disqualify, each confirmed.
- **Start Match double warning:**
  - Warning 1/2 (yellow) gives the reason; warning 2/2 (red) keeps its buttons locked for 2 s.
  - Its choices: Force Start, Grant Auto-Advance (BYE) or Assign Player Manually. The last two use
    `Bracket.fillEmpty`, which voids the pairings that fed that slot.
  - The server accepts the second step only within 2 minutes of its own warning to that staff member.
  - Every confirmed action goes to the audit list.

### Fair rounds (T2 leftovers)

- Tournament fighters gain no XP for the whole series, between rounds too (mixin on `giveExperiencePoints` /
  `giveExperienceLevels`).
- **Own gear = copies** (LeDok's D3, 2026-12-13): with `ownGear` on, each round the fighters get fresh copies of their
  own items, Trinkets included, while the originals wait in Eden's rental stash. At the end the copies go and the
  untouched originals come back, so there is no wear and no used consumables, and a crash can't duplicate anything.
  This needs Eden's `EdenRentalApi.beginOwnCopy` (requested from Eden_LD). Without it, own-gear rounds use the real
  items as before.
- One combat-log record per round stays (D4, 2026-12-13).
- Spell Engine cooldowns are cleared at each round's countdown, so every round starts with all spells ready. This is
  done by reflection, so there is no new dependency.

### Tournament admin panel (T7)

- **Where it shows:** in Eden's Moderation window as the section **Tournaments** (world group; needs Eden 1.3.162+).
  Without it, `/duel tournament admin` opens Duels' own screen with the same panel (424 × 288).
- **Header:** the tournament, its state, the entrants, and the buttons for each stage (create, open registration,
  close and seed, pause/resume Auto-Mode, cancel with a confirm, bracket).
- **Settings tab:**
  - every setting grouped into sections, with switches, drop-downs and number fields, each with a hint;
  - fields that can't change now are greyed out with the reason (started, "No progression", own gear, manual mode, …);
  - a box listing what's wrong with the settings, the kit count, and "Save as defaults".
- **Audit log and History tabs.**
- **Rights:** the permission node `duels_ld.tournament.admin` (LeDok's LuckPerms) or op level 2. This applies to the
  panel, the bracket's staff actions and the staff commands.
- **Audit:** every audited tournament action also goes to Eden's Staff log, section Tournaments (`tournament.<verb>`).
  Setting changes made while the tournament runs are audited too.
- Duels compiles against Eden 1.3.162. Older Eden still works: there is no Moderation section and no staff-log copy.

### First slice (T1–T3)

LeDok's spec of 2026-12-12; plan and decisions in `docs/PLAN-tournament.md`. This slice has manual starts and
commands only: no Auto-Mode, no bracket screen, no warning dialogs yet.

- **Bracket** (`tournament/Bracket`, unit-tested):
  - single elimination, sized to the next power of two, random seeding;
  - BYEs spread over the bracket, never BYE vs BYE in round 1;
  - BYE and forfeit cascades, so later rounds never stall;
  - `reopen` is locked once the winner has started the next match.
- **Settings** (`TournamentSettings`): every §1 option of the spec.
  - Defaults are in `config/duels_ld/tournament.json`; each tournament keeps its own copy.
  - Validation includes `bansPerPlayer × 2 ≤ kits − 1`.
  - "No progression" forces the skill tree off and fixed HP.
- **Storage:** one JSON file per tournament in `<world>/data/duels_ld/tournaments/`, written atomically after every
  change. After a crash, series that were running go back to pending.
- **Commands:** `/duel tournament`
  - players: `join`, `leave`, `bracket`, `ready accept|decline`;
  - staff: `create`, `settings`, `set`, `open`, `close`, `cancel`, `start <series> [force [reason]]`, `award`,
    `restart`, `dq`;
  - forced starts, awards, restarts and DQs go to the tournament's audit list.
- **Series** (`SeriesRunner`):
  - 60 s ready check through Eden click prompts, with chat links as the fallback;
  - pre-capture guard: dead, falling, lava or fire, or hit by a player in the last 10 s;
  - one free arena is locked per series;
  - outcomes: one side doesn't accept = technical loss; neither accepts = double DQ and staff are told.
- **Rounds** (`manager/TournamentRounds`): one duel per series, and the players stay in the arena between rounds.
  - Bans and picks are blind, using Eden 1.3.159's ban picker and its allowed-kit list; a timeout gives a random kit.
  - Each pick is lent with the tournament's skill-tree mode, and HP comes from the tournament level.
  - A timeout is decided by HP %, then damage dealt, then 30 s of overtime with healing ×0.5 (`LivingEntityHealMixin`).
  - A double KO or a full tie is replayed, at most `maxReplays` times in a row.
  - Disconnect handling: instant loss or a reconnect timer.
  - Each round has its own combat log record.
  - Buffs are stashed once per series and given back at the end.
- `EdenBridge`: ban picker, allowed kits, `keepSkillTree` per rental, rental end without the health reset, and click
  prompts. These are detected at runtime and fall back to no bans and the full kit list.
- Compiled against Eden 1.3.159.

## 1.10.0: ranked fairness: level sync and buff stash

LeDok's decisions of 2026-11-19. Briefs: `Issues/2026-11-19-ranked-level-sync-FOR-DUELS.md` and
`Issues/2026-11-19-duel-buffs-suspend-FOR-DUELS.md`.

- **Level sync (`rankedLevelSync`):**
  - Ranked fighters count as level 25 for max health.
  - Fallen Eden's skill nodes give +2 max HP each (Pufferfish's Skills modifiers `puffish_skills:*`). A transient
    `duels_ld:ranked_level_sync` modifier evens that out to `level × healthPerSkillPoint` (50) from the teleport to
    the end.
  - Fighters are healed to the new max.
  - Every end path removes it. Being transient, it also disappears after a crash or relog. A reconnect within the
    grace puts it back, along with the health the player had when they left.
  - Other node stats stay the player's own.
- **Buff stash (`buffStash`, ranked 1v1/2v2 by default):**
  - When the fight starts, after the rental pick, each fighter's mob effects are stored with their remaining time and
    removed. That includes infinite candy buffs such as `candies_ld:rainbow_shield`; only `keepEffects` stay.
    Absorption and Candies_LD's AHP pool (`CandiesApi`, Candies_LD 0.1.2+) are stored too.
  - Fighters get a chat line when their buffs go aside.
  - At every end (win, draw, forfeit, cancel, server stop), the fight's effects, absorption and AHP are cleared and
    the stash comes back.
  - The stash is world data (`duels_ld/buffs`), so offline players get it at their next login.
- `integration/CandiesBridge`: Candies_LD is a soft dependency.
- Reconnecting in the middle of a match keeps the health the player had when they left. Loading used to clamp it to
  the unsynced max.

## 1.9.0: duel combat log (live 2026-11-19)

LeDok 2026-11-18 (option D): fights are recorded by Arenas_LD's combat log, the same recorder its dungeon runs use.
Duels reaches it through `integration/ArenasBridge`; the API itself is being added by the Arenas_LD session.

- `ArenasBridge`: a soft bridge that is on only when the installed Arenas has the combat-session API. It has start,
  rejoin, end (record id plus per-fighter totals), cancel and openDetails.
- `DuelCombatLog`:
  - Recording starts when the countdown ends (after the rental pick and lend) and stops at the match end, before the
    cleanup and restore.
  - Cancelled matches and server stops store nothing. A reconnect within the grace rejoins.
  - Every fighter gets a [Fight details] chat link (`/duel log <record>`).
- `DuelsApi.MatchRecord.combatLog` (history field `combat_log`), `DuelsApi.combatLogAvailable()`,
  `DuelsApi.openCombatLog(viewer, id)`.
- `rental_results.jsonl` takes damage dealt and taken from the combat log when there is one, plus healed, top hit,
  kills and the record id.
- Config `combatLog` (`enabled`, `casual`, `wager`).
- Fix: saving the admin GUI reset `rankedRental` (1.8.0) to its defaults; it and `combatLog` are kept now.

## 1.8.0 — ranked duels on rental builds

LeDok's design, agreed 2026-11-09, with the level and timing decided 2026-11-18. Needs Eden_LD 1.3.120+, which has
the shared rental picker. Plan: `docs/PLAN-ranked-rental.md`.

- **Ranked 1v1 and 2v2 always use rental builds.** Casual and wager duels keep the player's own gear. Ratings are not
  reset.
- **Pick phase before the countdown.** After the teleport, fighters stay frozen, silenced and unhittable, and Eden's
  rental picker opens.
  - Everyone gets the level-25 presets (`rankedRental.level`) and 30 s to pick (`rankedRental.pickSeconds`).
  - The bossbar counts down. The phase ends early once everyone has picked.
  - Closing the picker prints a chat link; `/duel pick` reopens it.
  - Whoever didn't pick gets the preset recommended for their skill-tree class.
- **Lending.** Eden lends each fighter their pick, with the spells put into the lent book, and puts their own items
  aside. Fighters are healed to their new max health.
  - Every end returns the items: win, draw, forfeit after the reconnect grace, server stop. Offline players get them at
    their next login.
  - If a build can't be lent, the match is cancelled: everyone is restored, with no result, rating, stats or rewards.
- **Balance data.**
  - `DuelsApi.MatchRecord` has `loadout`, the kit id or "" for own gear; history saves it.
  - Every rental match appends a line to `<world>/duels_ld/rental_results.jsonl` with mode, result, duration, and per
    fighter the kit, class, level, spells, and damage dealt and taken (capped at max health per hit).
- Without Eden rental, or with no presets at the level, ranked runs with the players' own gear and logs a warning.
  `rankedRental.enabled: false` turns it off.
- Dev only: `libs/devrun/` gained Kits_LD, Pufferfish Skills, Trinkets and Jewelry for the test runs.

## 1.7.3 — arena cleanup, death crash

- **Fixed a disconnect when a fighter "died".** The 1v1 death hook (and the 2v2 last-death,
  `/duel surrender` and staff draw) ended the duel inside the damage handling. The cross-dimension
  teleport out then desynced the player's chunk tracking: a `DistanceManager` NPE on their next
  movement packet, and the client dropped (live, 2026-11-02). Fights now end on the next server
  tick. If two results land in the same tick, the first one stands.
- **Arenas are cleaned between fights** (`ArenaCleanup`). Before, Spell Engine summons,
  projectiles and drops stayed in the arena and came back in the next fight there, on top of
  new ones (an exploit).
  - An arena is swept when a fight starts, again when its countdown ends (entities load a few
    ticks after their chunk), and when it ends, before anyone is teleported out.
  - A sweep removes projectiles, dropped items, XP orbs, clouds, TNT, falling blocks and
    unowned mobs from the arena bounds. It keeps players and fixtures (armor stands, item frames,
    paintings, leash knots, display/marker/interaction entities, NPCs_LD NPCs).
  - **Nothing a player owns is deleted at the end of a fight.** Pets and Spell Engine summons
    alike are teleported to their owner once the players are out. A Saint's Dragons binder empties
    itself on summon, so deleting a dragon would lose it for good; spell summons expire on their own
    timer. An offline owner's entities stay where they are.
  - At the start of a fight, Spell Engine summons that loaded from disk are removed. That's the
    exploit: usually a fighter's own leftover, which "return to owner" would put straight back in
    the arena. Real pets are kept.
  - Anything else freshly spawned in the arena during the fight is removed at the end, fixtures
    included. Freshness is tracked through `ServerLevel.addFreshEntity`, so entities loading from
    disk with their chunk never count.
  - Every sweep that removes something is logged with counts by type, for moderators:
    `[Duels] Arena <name> cleanup (<stage>, A vs B): removed {...}, kept N …`, plus a line per
    entity returned to its owner.

## 1.7.2 — EMI off the stake screen

Deployed 2026-10-26 (Prism, pack, live) by the Eden session; live at the next restart.

- Fixed: with EMI installed, clicking a stake slot could open an EMI recipe instead of placing the
  item. EMI hooks every container screen for input, and without bounds it laid its (invisible)
  favorites and index panels out under the stake screen. A small EMI plugin
  (`client/compat/DuelsEmiPlugin`, the "emi" entrypoint) now claims the whole stake screen, so EMI
  neither shows nor handles anything there (no EMI on player screens). EMI stays optional.

## 1.7.1 — themes follow the Eden hub

Deployed 2026-10-26 (Prism, pack repo, live) with Eden_LD 1.3.13; live at the next restart.

- The player screens (matchmaking, stake, offer, review) have four looks:
  - **Hub theme:** the theme picked in the Eden hub (parchment, dark, overgrown, stone tablet,
    and any resource-pack theme). It's read from Eden's `EdenHubThemeApi` (Eden 1.3.13+) when a
    screen opens, and an open screen rebuilds when the hub theme changes. This is the default
    when Eden has the API.
  - **Parchment:** Duels' own copy of the family parchment look. It works without Eden, and it's
    the default when Eden doesn't have the API.
  - **Modern** and **Vanilla**, as before.
- The header button cycles through them and shows the next one. The choice is still kept in
  `config/duels_ld_client.json`.
- Staff screens (matchmaking settings, arena manager) stay Modern.

## 1.7.0 — wager stake screens

Deployed 2026-10-26 to the Fallen Eden pack and live server, with Eden_LD 1.3.12; live at the next restart.

- **Create screen** (`/duel`, `/duel <player>` for a personal challenge, or Eden's "Create duel"):
  - 9 stake slots, coins with your balance shown, and an optional comment;
  - the fight rules and the honesty warning;
  - your inventory: items that can't be staked show red with the reason, and can't go into the slots.
  - "Post listing" opens a summary first. The stake moves into the duel bank only after that.
- **Offer screen** (`/duel terms <#>`, the [Terms] buttons, Eden's "Offer a stake"):
  - the author's stake with full item tooltips, their comment and a live countdown;
  - your stake slots;
  - coins locked to the author's amount when the listing has coins.
  - "Offer stake" shows the loss warning first.
- **Review screen** (`/duel review <offer>`, the [Review] button, Eden's "Review"):
  - both stakes side by side, what the winner gets, and whether the challenger is online.
  - Accept goes through the loss warning, unless the Eden setting turns it off. Decline returns the
    challenger's stake.
  - A "Don't ask again" box appears once Eden can store the setting.
- Closing a stake screen gives back whatever is in its slots. While coins are being taken the slots
  are locked, and the server checks everything again.
- **`DuelsApi`:** `openCreate(ServerPlayer, @Nullable UUID)`, `openTerms(ServerPlayer, int)` and
  `openReview(ServerPlayer, int)`.
- Chat buttons now open the screens: [Review] on new offers, [Terms] on challenges and in `/duel list`.
- Wager actions refuse a dead player, instead of opening a screen that closes at once.
- "1 item" instead of "1 items".

## 1.6.0 — wager duels, server side (in progress)

Players stake items and/or Economy_LD coins on a 1v1. The winner takes both stakes; every other
ending (cancel, timeout, decline, draw, restart) returns them. Plan: docs/PLAN-wager-duels.md.
This release has the server side; the stake screens came in 1.7.0. Staff can still stake the
held item with `/duel wager test …`.

- **Duel bank** (world data `duels_ld/wager_bank`):
  - It holds every listing, offer, stake, finished duel and timestamped action log, and the
    deliveries still owed.
  - It's written to disk (atomically) before anything leaves a player.
  - Player data is saved right after items enter or leave an inventory, so a crash can't leave a
    stake both in the bank and with the player.
  - On startup every open listing and offer is refunded by mail. Deliveries that were cut off
    resume, and a mail that may already have been sent is looked up by its nonce first.
- **Rules (all numbers in `config/duels_ld/wager.json`):**
  - Listings last 30 min; personal challenges via a target.
  - Up to 5 offers per listing and 3 active offers per player.
  - The challenger's coins match the author's.
  - Minimum stake: 1 item or 50 coins.
  - 30 s ready check, with clickable [Ready]/[Decline] and a countdown bar.
  - The start waits if a player was hurt in the last 15 s.
  - 3 failed ready checks in 10 min block offering and accepting for 10 min.
  - Relisting waits 1 min; re-challenging the same player waits 2 min.
  - Players offline for more than 2 min lose their waiting listing or offer (refunded).
  - Arenas are shared with ranked 1v1, and wager fights wait in line behind each other.
  - Fights last 5 min in the player's own gear. Nothing drops, a timeout is a draw, and
    `/duel surrender` gives the win away. The reconnect window is 60 s.
  - Wager fights never touch ratings, ranked stats or ranked history.
- **Payouts:** coins go straight to the balance (by mail when offline). Items go to the inventory,
  and the rest goes by Economy_LD mail; every refund or win also leaves a letter.
- **Banned items:** anything that hides items inside it (filled shulker boxes, bundles, modded
  backpacks, loaded crossbows, unrolled loot), the tag `duels_ld:wager_banned`, and the config list.
- **Eden_LD 1.3.11:**
  - Complaints go to Eden's Moderation with the duel log (`/duel report <#> <text>`).
  - The hub settings "personal challenges" and "skip loss warning" are respected.
- **Commands:**
  - `/duel cancel|ready|decline [#]|surrender|accept <offer>|reject <offer>|withdraw <offer>|list|report`
  - staff: `/duel wager list|log <#>|cancel <#>`
- **`DuelsApi` wager surface** for Eden's hub pages: `listings`, `myWagers`, `wagerHistory`,
  `wagerStats`, the actions, `WagerResult` with `message()`, and the `onWagerChanged` and
  `onListingsChanged` listeners.
- **Requirements:** Eden_LD 1.3.11+ and Economy_LD 1.0.2+ for wagers. The bundled VectorLib is now 0.7.2.

## 1.5.0 — VectorLib instead of owo-lib

- The matchmaking screen (B), the admin settings screen (`/duel admingui`) and the arena manager
  (`/duel arena gui`) are rebuilt on VectorLib. owo-lib is no longer a dependency.
- VectorLib 0.6.2 is bundled inside the jar (jar-in-jar), so there is nothing extra to install.
- The screens look the same as before, and the Modern/Vanilla theme switch is kept. The vanilla
  look now draws vanilla's own panel and slot textures instead of owo's.
- Pressing Enter in the create and rename fields of the arena manager now confirms.
- Typed admin values survive a window resize.

## 1.4.0 — API for Eden's Duels tab

- **`DuelsApi`** (`net.ledok.duels_ld.api`, documented in API.md) exposes:
  - stats (rating and W/L/D per mode, today's rewards);
  - leaderboards and rank;
  - match history;
  - queue join, leave and state, with a `QueueResult` instead of chat;
  - listeners for queue changes and match start and end.
  The API doesn't depend on Eden_LD.
- Wins, losses and draws are now counted **per mode**. The old totals stay as all-time totals, and
  the per-mode counters start at 0.
- **Match history:** the last 20 matches per player are saved in world data (`duels_ld/history`).
- Reading a rating no longer stores it. Before, opening the matchmaking screen put a player on the
  leaderboard at the starting rating. Leaderboards now list only players with a match in that mode,
  plus older players whose rating has moved.
- Reading today's reward total no longer creates an entry either.
- `/duel stats` shows rating, rank and W/L/D per mode plus all-time totals. The matchmaking screen
  shows W/L/D under each rating.
- Queueing for a mode that has no arena set up is refused ("No arena is set up for this mode yet")
  instead of waiting forever. Queueing twice now says you're already queued.
- Draws are recorded for offline players too. Before, a 1v1 draw only counted for players who were
  online when it ended.

## 1.3.0 — parties come from Eden_LD

- **Parties now come from Eden_LD.** Players form parties in Eden's hub (F4). Duels' own party system
  is gone, and Eden is required for 2v2 parties. Without Eden, 2v2 is solo-queue only.
- 2v2 party queue: only the Eden party's leader can queue, and the party must have exactly 2 members.
  Bigger parties are refused rather than having two members picked. The queue is keyed by Eden
  party id, so a change of leader doesn't matter. Any membership change (join, leave, kick, disband)
  drops the party from the queue. Parties are no longer disbanded when a match starts.
- **Friendly fire:** Eden blocks damage between partymates and guildmates. Every match participant
  now has that protection suspended for the whole match (reason `duels_ld:match`), so Eden
  partymates or guildmates matched against each other can fight. The suspension is restored when
  the match ends or the server stops, and re-applied when a player reconnects mid-match. Duels' own
  team rules still decide who may hit whom.
- Matchmaking screen: the party panel (invite field, invite banner, accept/decline) is replaced by a
  read-only "Party: <name> (n/2)" line with a hint to open the hub.
- Removed: `/duel party create|invite|accept|leave|disband` and the `party_invite`,
  `party_accept`, `party_decline` and `sync_party` packets.
- Build: Eden_LD (and VectorLib for the dev runtime) from `libs/`. Loom 1.18, Gradle 9.7.1 and
  Fabric Loader 0.19.3, to match Eden.
