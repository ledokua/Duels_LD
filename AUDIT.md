# Duels_LD audit — 1.17.2 (the build live runs)

- **Date:** 2026-12-19
- **Source:** commit 70915f7 (`duels_ld-1.17.2.jar`).
- **Paths:** relative to `src/main/java/net/ledok/duels_ld/`. Line numbers are from 70915f7.
- **Method:** read-only review. Nothing was built, run or changed.
- **Status tags:**
  - **CONFIRMED:** traced through the code, including the existing safeguards.
  - **POTENTIAL:** the code path is real, but the trigger depends on the environment or on timing.
- **Already fixed after 1.17.2:**
  - 1.17.3 blocks the watcher teleport (part of H-5).
  - 1.17.4 changes only the `activeArenas` default.
  - Neither is live yet.
  - **1.17.5 (2026-12-19) fixes C-1 and H-1 to H-5.** Built and tested (56/56); not committed, not on TEST. See the CHANGELOG.

**Mod in brief:**
- Fabric 1.21.1 (Mojang mappings), Fabric API 0.116.7.
- Required: BusyLib, VectorLib 0.7.2.
- Optional, through reflection bridges in `integration/`:
  - Eden_LD: rentals, mail, moderation, hub, parties;
  - Economy_LD: coins, mail;
  - Arenas_LD: combat log;
  - Candies_LD, Placeholder API, Spell Engine/Trinkets.
- Features:
  - 1v1/2v2 arena duels with a ranked MMR queue and rental kits;
  - wager duels, where item and coin stakes are held in a persisted bank and paid out by mail;
  - single-elimination tournaments with a schedule, rewards, staff panel and spectating.

**Counts:** Critical 1 · High 5 · Medium 14 · Low 14.

---

## Critical

### C-1 Cancelling a wager listing during its ready check (or through the API during the arena wait) refunds both stakes, but the fight still goes ahead — CONFIRMED
- **Where:**
  - `wager/WagerManager.java:256-271` (`cancelListing`), `:936-954` (`closeListing`);
  - `:1169-1190` (tick), `:527-567` (`failReadyCheck`), `:569-633` (`bothReady`), `:636-680` (`tryStartFight`), `:686` (`onFightEnd`);
  - entry points: `command/WagerCommand.java:135-136` (`/duel cancel`) and `api/DuelsApi.java:380` (the Eden hub calls it from `compat/duels/DuelsWagers`).
- **Problem:** `cancelListing` refuses only `FIGHTING`. For a `PREPARING` listing, `closeListing` queues refunds for the author's stake and every open offer, including the accepted one. It does not remove the `ReadyCheck`, the `arenaQueue` entry or the busy marks. `adminCancel` (`:765-773`) does all three. Nothing downstream checks the listing status again:
  - If both players are ready, the next tick runs `bothReady` → `tryStartFight`. That sets `FIGHTING` and starts the duel, and `onFightEnd` pays out `l.stake + o.stake`, which were already refunded.
  - On a timeout or decline, `failReadyCheck` sets the listing back to `ACTIVE` and the offer to `PENDING`, or refunds the challenger a second time. The reopened listing refunds the author again when it expires or is cancelled.
  - `/duel cancel` sends players in the arena queue to `leaveArenaQueue` first, which is safe. The hub API path skips that and hits the same bug from the arena wait.
- **Impact:** items and coins are duplicated from nothing. It can be repeated every relist cooldown (60 s) by two cooperating players or a player and an alt.
- **Fix:**
  - `cancelListing` should accept only `ACTIVE`, or run the full `adminCancel` cleanup.
  - `closeListing` should always remove `readyChecks`/`arenaQueue` entries for the listing number.
  - `failReadyCheck`, `bothReady` and `tryStartFight` should check that the listing is `PREPARING` and the offer is `READY_CHECK`/`FIGHTING`, and otherwise drop the check.
  - Check the live wager bank log for "Listing closed: author cancelled" followed by ready or fight lines for the same number.

## High

### H-1 Tournament staff rights reach console level: reward commands run at op 4, and coin/item rewards are unlimited — CONFIRMED
- **Where:**
  - `tournament/TournamentManager.java:982-993` (`performPrefixedCommand(srv.createCommandSourceStack().withSuppressedOutput(), line)`);
  - `tournament/SettingsEditor.java:62-63` (any String setting can be set);
  - `tournament/StaffRights.java:28-38` (node `duels_ld.tournament.admin`, else op 2);
  - `AdminSync.java:135, 175-185`, `TournamentSchedule.java:247-255`, `command/TournamentCommand.java:225-229`.
- **Problem:** `rewardCommand1-4` are ordinary settings that anyone with the tournament-admin node or op 2 can edit in the panel, in the schedule or with `/duel tournament set`. They run as the server at op 4, with their output hidden. The same people can set `rewardCoins1-4` up to 10,000,000 each, and `reward_item_add` copies the held stack without taking it. Rewards can then be won in a 2-player tournament against an alt.
- **Impact:** an event-staff node becomes `/op`, `/stop` and LuckPerms edits through the console, plus unlimited currency and items.
- **Fix:**
  - Make `rewardCommand*` config-file-only, or require `hasPermission(4)` to set them, and refuse them in `schedule_set`.
  - Use a separate node, or op 4, for coin and item rewards.
  - Log every reward edit to Eden's staff log, not only while a tournament runs.

### H-2 The player name goes into the reward command unescaped — POTENTIAL
- **Where:** `tournament/TournamentManager.java:989` (`command.replace("{player}", name)`).
- **Problem:** online-mode names are limited to `[A-Za-z0-9_]`. On an offline-mode server, or behind a proxy that forwards names, a name such as `@a`, or one containing quotes or braces, changes the selector or breaks the command's JSON/SNBT arguments. That command runs at op 4 (H-1).
- **Impact:** a placed player can redirect the reward, for example to every player. Whether this applies depends on the live server's online-mode and proxy setup, which I did not check.
- **Fix:** substitute the UUID (`{uuid}`), or refuse to run the command and log it when the name doesn't match `^[A-Za-z0-9_]{1,16}$`.

### H-3 A wager challenger can be put into two ready checks or arena waits, and a second fight starts while one is already running — CONFIRMED (cause), POTENTIAL (consequences)
- **Where:** `wager/WagerManager.java:422-428` (`acceptOffer` challenger checks), `:1449-1456` (`busyElsewhere` ignores `IN_DUEL`), `:636-676` (`tryStartFight` checks nothing again); `manager/DuelManager.java:404-406` (`backupStore.put`).
- **Problem:**
  - The author is checked with `canAct` (ready check, arena queue, staking). The challenger is not.
  - A challenger may have 3 open offers, so two authors can accept within the same window.
  - `tryStartFight` runs later from the arena queue and checks only that both players are online.
- **Impact:**
  - The second start overwrites the player's real pre-duel backup with a position inside the arena.
  - It remaps their duel, so results and payouts can land in the wrong fight.
  - `/duel ready` answers an arbitrary check, so the other one times out and penalizes the player.
- **Fix:**
  - Run `canAct(challenger)` in `acceptOffer`.
  - Check `isInDuel` and `busyElsewhere` again for both players in `tryStartFight`, and refund without a penalty when either fails.

### H-4 Wager refunds and winnings put into the inventory of a player on the death screen are lost — CONFIRMED
- **Where:** `wager/WagerManager.java:995-1047` (items step), `:1512-1514` (`online()` returns the dead entity).
- **Problem:** items are added to the dead `ServerPlayer`'s inventory and marked delivered (`itemsSplit = true`). On respawn, vanilla copies the old inventory only when `keepInventory` is on. Deliveries are triggered by things the recipient doesn't control: an expiry, the author declining, `author_fought`, a staff cancel, or the 1-second retry.
- **Impact:** staked items are lost for good.
- **Fix:** deliver to the inventory only when the player `isAlive()`, is not removed and is not disconnected. Otherwise leave the delivery pending or send it by mail.

### H-5 Spectators can teleport to any online player (tournament watchers and eliminated 2v2 fighters) — CONFIRMED
- **Where:**
  - `tournament/TournamentSpectate.java:162-165, 243-275`: the leash runs only at the end of the tick. **Fixed in 1.17.3**, not live yet.
  - `manager/DuelManager.java:1395, 1679`: eliminated 2v2 players are put in spectator mode. The leash at `:1721-1760` skips other dimensions (`:1751-1753`). **Still open in 1.17.4.**
- **Problem:** vanilla spectator mode handles `ServerboundTeleportToEntityPacket` across every dimension. The pull-back comes a tick later, after the client has the target's position, dimension and nearby chunks. Eliminated 2v2 players aren't pulled back across dimensions at all.
- **Impact:** any non-busy player can find any online player's location (bases, hiding spots) through "watch". Eliminated fighters can also scout for their teammate.
- **Fix:** 1.17.3's `SpectatorTeleportMixin` covers watchers. Extend the same check to eliminated duel spectators: allow only targets inside the arena, and pull them back across dimensions.

## Medium

### M-1 The ranked queue stalls when the player at its front has no opponent in range — CONFIRMED
- **Where:** `manager/MatchmakingManager.java:387-394` (1v1 tries only `queue1v1.peek()`), `:461-467, 772-783` (solo 2v2 tries only the first 4, in one split), `:675-681, 692-710` (parties).
- **Problem:** the search range is capped (`mmrRangeMax` 400). Example: with A=1450, B=1000 and C=1010 queued, B and C never get a match while A waits, and nothing times A out.
- **Impact:** as ratings spread over a season, ranked matching quietly stops for everyone.
- **Fix:**
  - Try every seeker in join order (or every pair sorted by difference).
  - For solo 2v2, try all 3 team splits of a sliding 4-player window.

### M-2 A player can be in two queues or pending matches at once, and a waiting 2v2 collapses for the other three — CONFIRMED
- **Where:** `manager/MatchmakingManager.java:128-146`, `:583-586` (`removeFromOtherQueues` skips `partyQueue2v2`), `:734-744` (the pending 2v2 path doesn't dequeue).
- **Problem:** members of a 2v2 that is waiting for an arena stay in the 1v1 queue. If one of them gets a 1v1, `processPending2v2` (`:524-529`) cancels the 2v2 for the other three and doesn't re-queue them (`:639`).
- **Fix:** whenever a match forms (started or pending), take every member out of every queue, including the party queue.

### M-3 Config and data files: a parse error stops the server from starting, or the file is overwritten — CONFIRMED
- **Where:**
  - `manager/MatchmakingConfigManager.java:54-78`: only `IOException` is caught; it writes with `new FileWriter` and no temp file.
  - `manager/MatchmakingManager.java:336-342` and `client/MatchmakingAdminScreen.java:114-178`: NaN, Infinity and `1e400` pass validation.
  - `tournament/TournamentSchedule.java:69-106` (line 82 `o.get("id").getAsString()` is outside the inner try) and `:307-334`.
  - `tournament/TournamentConfig.java:116-140`.
- **Problem:**
  - A typo in `matchmaking_config.json` or in a schedule entry (missing `id`, wrong type) throws an uncaught exception during `SERVER_STARTING`, so the server doesn't boot.
  - A NaN entered in the admin GUI makes Gson throw while writing, which leaves a truncated config file. The next boot then fails.
  - If the file loads with errors (or not at all), the next stop or panel edit rewrites it from memory, and the unreadable entries are lost.
  - The save at stop also overwrites edits made on disk without `/duel reload`.
- **Fix:**
  - Reject values that aren't finite, and give every field an upper limit.
  - Catch `RuntimeException` for each entry and for the whole file.
  - Never overwrite a file that failed to load; back it up as `.broken`.
  - Use temp-file plus `ATOMIC_MOVE` writes, as WagerBank and TournamentStore already do.
  - Save only when the config has changed.

### M-4 Stored data is quietly replaced or brought back — CONFIRMED (code), POTENTIAL (trigger)
- **Where:**
  - `manager/ArenaManager.java:260-281`, `MMRManager.java:109-125`, `StatsManager.java:46-58`: the legacy JSON is imported again whenever the store is empty.
  - `MmrSavedData.java:53-56`, `StatsSavedData.java:46`, `MatchHistoryStore.java:29-31, 85`, `ArenaSavedData.java:54`: `.result().ifPresent`; the enum `valueOf` throws.
  - `tournament/TournamentStore.java:53-55` with `TournamentManager.java:214-225`: an unreadable `tN.json` is skipped and `nextId` gives out `tN` again.
- **Impact:**
  - A season reset, or deleting every arena, brings the old JSON data back at the next start.
  - One bad entry in a `.dat` file empties the whole store, and the next match end saves the empty store over it with nothing logged.
  - A broken tournament file is overwritten by the next new tournament.
- **Fix:**
  - Rename legacy files after importing them (`.migrated`).
  - Use `resultOrPartial(LOGGER::error)` and make the enum codecs return errors instead of throwing.
  - Back up any file that failed to load before it is next written.
  - Have `nextId` count the file names on disk too, and rename unreadable files to `.broken`.

### M-5 Wager stake items in the stake screen drop on the ground on disconnect, death or server stop — CONFIRMED
- **Where:** `wager/WagerStakeMenu.java:240-252` (`removed` → vanilla `clearContainer`).
- **Problem:** for a dead or disconnected player, `clearContainer` drops the items. On logout, the player is saved before the menu closes, so the items are in neither the saved inventory nor the bank.
- **Impact:** valuable items are left at the logout spot, where anyone can take them, or they despawn.
- **Fix:** in `removed`, add the items back to the inventory and save the player again, or create a bank delivery for them.

### M-6 Coins and mail have retry/crash windows that can lose or double-pay currency — POTENTIAL
- **Where:**
  - `wager/WagerManager.java:830-861`: coins are taken before anything is written to the bank, and the failure refund at `:853` is fire-and-forget.
  - `:1067-1083`: a mail retry runs without the `mailSent(nonce)` check that recovery uses.
  - `:1125-1133`: coin re-payment on recovery (a documented trade-off).
  - `:1031-1046, 1147-1151`: small crash windows.
  - `tournament/TournamentMail.java:28-32, 76-121`: `mailed` is written only in the callback, a send can be retried after `IN_FLIGHT_MS` while the first is still running, and Eden doesn't de-duplicate.
- **Impact:** in rare failure cases (a stop, crash or slow database during a send), winnings or rewards are paid twice or coins are lost.
- **Fix:**
  - Persist a "sending" marker with a nonce before every take or send.
  - Pass an idempotency key to Economy_LD and Eden mail (the delivery or tournament nonce), and check it before any retry.
  - Never resend just because a timer ran out.

### M-7 A crash after a mid-duel disconnect leaves the player stuck in the arena with permanent bonus HP — POTENTIAL
- **Where:** `manager/DuelManager.java:404-406, 1278-1289` (`addPermanentModifier`), `:1410-1413`; `DuelBackupStore.java:99-108` (only `setDirty`).
- **Problem:** the player's `.dat` file is saved at disconnect, with the arena position, battle game mode and `battle_extra_health`. The backup store is saved only at autosave. If the server crashes in between, the player has no backup and no duel at the next login.
- **Fix:**
  - At login, remove the battle HP and rank-sync modifiers when the player is in no match.
  - Write the backup to disk right after it is stored.
  - Fallback: a player in the battle game mode inside an arena, with no match and no backup, goes to world spawn in survival.

### M-8 Duel scoreboard teams outlive a server stop and replace the player's own team — CONFIRMED
- **Where:** `manager/DuelManager.java:342-352, 526-537` (setup, with `HIDE_FOR_OTHER_TEAMS` at `:348`), `:608-647` (`onServerStopping` doesn't remove them), `:891-895, 1033-1041`.
- **Impact:**
  - After a restart that interrupts a match, players keep the red or blue name color and the arena prefix, and their nametag stays hidden from others.
  - `duel_team_*` teams pile up in `scoreboard.dat`.
  - The team a player was in before the duel is lost.
- **Fix:**
  - Remove both teams in `onServerStopping`, and remove every `duel_team_*` team at `SERVER_STARTED`.
  - Remember each player's previous team and put them back in it.

### M-9 Relogging during a fight resets the player to their spawn point and pauses the clock, with no limit — CONFIRMED
- **Where:** `manager/DuelManager.java:1379-1380, 1398, 1419-1426` (`resumeIntoArena` teleports to the spawn), `:686-694, 1585-1592` (pause).
- **Impact:** a player who is losing can escape the opponent, cut off combos and freeze the timer, as often as they like. This affects the fairness of ranked and wager fights.
- **Fix:**
  - Once the fight has started, keep the position the player logged back in at, unless it's out of bounds.
  - Limit reconnects or total paused time per match, then forfeit.

### M-10 In 1v1, mob and environment damage is allowed during the countdown and the rental pick, and a death then loses the match — CONFIRMED
- **Where:** `manager/DuelManager.java:220-231` (a non-player attacker → `return true`), compared with the 2v2 branch at `:161-164`; `ALLOW_DEATH` at `:298-324` has no countdown check.
- **Impact:** a damage-over-time effect, fire, a fall or a stray mob during the pick phase (about 30 s on live) gives the opponent a ranked win.
- **Fix:** block all damage during `isCountdown()` in the 1v1 branch, as the 2v2 branch does.

### M-11 A matched player can be teleported while dead, and nobody is asked to accept a ranked match — POTENTIAL
- **Where:** `manager/MatchmakingManager.java:398-402, 479-485, 720-730`; `DuelManager.java:1262-1270`.
- **Problem:** the queue checks only that players are online and not busy. A queued player who died in PvE is still teleported, their backup is taken, and their HP is set on the dead entity. Players in the middle of a boss fight or flight are pulled out instantly.
- **Fix:**
  - Treat dead, removed or spectator players as unavailable for now, and keep their queue entry.
  - Consider a short accept prompt, as tournaments already have.

### M-12 Tournament players aren't held during the ready check — CONFIRMED
- **Where:** `tournament/SeriesRunner.java:253-278, 315-341`; `TournamentManager.java:150-156` (`isCompeting` is never called).
- **Problem:**
  - A player who accepted can still join a queue or a wager, and then loses the series at launch.
  - A disconnect after accepting forfeits at once, with no reconnect grace.
  - `launch` doesn't check for an Arenas run, so a player is pulled out of a dungeon or raid.
  - Once both have accepted, the wait for an arena has no timeout, so Auto-Mode can stall.
- **Fix:**
  - Mark both players busy (`duels_ld:tournament_ready`) from the start of the check until launch.
  - Check `busyElsewhere` in `launch`.
  - Add a reconnect grace and a maximum arena wait; after that, the series goes back to PENDING, not a forfeit.

### M-13 Admin actions can hit the wrong tournament — CONFIRMED
- **Where:** `tournament/AdminSync.java:94-95` (`if (t == null || t.state.isOver()) t = selected(...)`); `client/TournamentAdminPanel.java:226-230, 1645-1663`.
- **Problem:** an action that names a tournament which has just finished or been cancelled goes to the newest open tournament instead. This covers open, close, cancel, pause, resume, set and reward edits. The client's Cancel confirmation sends whichever tournament is shown at click time.
- **Fix:**
  - Fall back to the shown tournament only when the id is empty; otherwise reply with an error.
  - Capture the tournament id when the confirmation opens.

### M-14 The wager bank is never pruned and is rewritten in full on the server thread — CONFIRMED
- **Where:** `wager/WagerBank.java:157-279` (`flush`); 23 `bank.flush()` calls in `WagerManager` (4-6 for each delivery); `tick()` at `:1192-1221`; `openOffersOn` at `:1370-1380` scans every offer.
- **Impact:** tick time and disk writes grow for as long as the server runs: every listing, offer, finished fight and log line ever made is gzipped and written each time, and scanned every second.
- **Fix:**
  - Archive closed listings and offers, keeping finished fights and logs for the complaint window.
  - Index offers by listing.
  - Combine flushes made in the same tick.

## Low

### L-1 Ending a ranked rental gives back full HP
- `manager/RankedRental.java:210`: `EdenRentalApi.end(server, uuid)` sets health to the session's HP share, which overwrites the pre-duel HP Duels has just restored. Losers were healed to full in `ALLOW_DEATH`.
- **Fix:** end online rentals with `endRentalKeepHealth`, or with an explicit health value. CONFIRMED (checked against the Eden source).

### L-2 The duel end path isn't exception-safe
- `manager/DuelManager.java:897-972`.
- The match state is removed first, then Eden, Arenas and the `DuelsApi.fireMatchEnd` listeners are called with no try/catch (`api/DuelsApi.java:447-452`). The wager is settled last.
- If any of these throws, the restore, the arena release and the payout are skipped, and the exception can crash the tick.
- `ArenasBridge` catches only `RuntimeException`, so a `NoSuchMethodError` from a changed Arenas_LD version gets through (`integration/ArenasBridge.java:131-186`).
- **Fix:** wrap each outside call, settle the wager first, and put the cleanup in `finally`. POTENTIAL.

### L-3 Arena item deletion
- The arena sweep (`manager/ArenaCleanup.java:123-143`) deletes items a player dropped in the arena, including drop leftovers that didn't fit back into the inventory (`mixin/PlayerDropMixin.java:58-68`) and Eden overflow from a rental end. The sweep runs before `endRentals` (`DuelManager.java:927-931`).
- `PlayerDropMixin:38-47` cancels death drops without keeping the inventory. If a death gets past `ALLOW_DEATH`, the items are deleted.
- POTENTIAL.

### L-4 Restart or award brings kicked or blocked players back into the bracket
- `tournament/Bracket.java:323-325`: `reopen` clears the forfeit flags.
- `Bracket.champion()` doesn't exclude withdrawn players, so a kicked player can win and get the rewards. CONFIRMED.

### L-5 Reward commands: failures are silent and can be lost
- Suppressed output, and the return value isn't checked, so a typo still counts as given (`TournamentManager.java:988-1004`).
- The commands run inside the JOIN event (`:70, 951-975`), against the project's no-teleport-in-JOIN rule.

### L-6 No upper limits on tournament settings
- `tournament/TournamentSettings.java:185-205`.
- `roundSeconds + overtimeSeconds` can overflow `int` (`manager/TournamentRounds.java:409`), which ends the round at once. `maxReplays` has no cap.

### L-7 Bracket subscribe isn't rate-limited
- `tournament/BracketSync.java:62-76`: any client can make the server rebuild the bracket (O(n²)) and send it again as often as it likes.
- Draft tournaments are also served by id to non-staff.

### L-8 Random kit pick can crash the tick
- `manager/TournamentRounds.java:296-306`: `nextInt(allowed.size())` throws when carry-over bans and a preset reload leave no kits. POTENTIAL.

### L-9 The admin panel payload can exceed the 1 MiB limit
- `tournament/net/AdminSyncPayload.java:21`: full reward item JSON for every place and every schedule entry. Large NBT items would disconnect the staff member. POTENTIAL.

### L-10 Arena rules don't match the queue or tournament rentals
- `ArenaManager.hasArenaFor` (`:111-118`) counts rented arenas, so the queue says "queued" for the whole tournament.
- `pickArena` (`:218-239`) doesn't skip arenas whose dimension is missing.
- Delete and rename ignore rentals; renaming un-rents the arena.
- GUI arena names skip the command's `word()` rule (`ArenaGuiHandler.java:39-58`).

### L-11 Wager grief and spam
- A challenger who leaves the arena wait closes the author's whole listing, with no penalty (`WagerManager.java:511-525`).
- Offer and withdraw cycles send unthrottled mail and flushes (`:339, 346-367, 1053`).
- Listing comments aren't filtered for `§` or control characters (`network/WagerSubmitPayload.java:189`).
- Stuck deliveries have no staff tool, and unclaimed payout mail expires (`EconomyBridge.java:91`).

### L-12 Matchmaking UX
- The client can't tell "waiting for arena" from "searching".
- Re-queued survivors lose their widened MMR range.
- Survivors of a cancelled pending 2v2 aren't re-queued (`MatchmakingManager.java:625-649`).
- Offline entrants are dropped at the scheduled start without a notice (`tournament/TournamentAuto.java:77-80`).
- The rental pick deadline keeps running while a fighter is offline (`RankedRental.java:71, 146`).
- The disconnect notice shows the config grace, not the real one (`DuelManager.java:1346, 1354`).

### L-13 Damage and pets
- Outside mobs, pets and summons can damage fighters, because only player attackers are filtered (`DuelManager.java:190-195, 220-229`).
- An offline owner's pet stays in the arena for the next fight (`ArenaCleanup.java:102-105`).

### L-14 Small issues
- Backup policy is inconsistent: `put` for 1v1, `putIfAbsent` for 2v2 (`DuelManager.java:355-356, 404-406, 495-498`).
- The post-match guard can loop if the return point is inside the arena (`:2001-2081`).
- `onFreshEntity` copies and sorts the arena list for every entity spawn while a fight runs (`ArenaCleanup.java:58-69`).
- The wand's Shift+scroll also works inside open GUIs (`mixin/client/MouseHandlerMixin.java:17-24`).
- Static queue and arena state isn't cleared at `SERVER_STOPPED`, which only matters for single player and LAN.
- The stake screen's balance is a snapshot from when it opened.

---

## Coverage and limitations
- **Read in full:**
  - `manager/` (DuelManager and the other lifecycle classes, MatchmakingManager, the MMR/stats/history stores, ArenaManager, ArenaWand, ArenaGuiHandler, ArenaCleanup, RankedRental, DuelBuffs);
  - `wager/` (all files), `tournament/` (all files except AdminView/BracketView), `command/` (all three), `mixin/`;
  - `integration/` (ArenasBridge, SpellBooks, EconomyBridge, LeaderboardPlaceholders, and the relevant parts of EdenBridge);
  - the C2S payload receivers, and `DuelsLdMod`.
- **Skimmed:** the drawing and layout code of BracketScreen, TournamentAdminPanel and the wager and matchmaking screens.
- **Not read:** UiTheme, DuelsScreen, the EMI plugin, CandiesBridge, the AdminView/BracketView JSON models.
- **Checked and found sound:**
  - Every C2S payload and staff command is permission-checked on the server.
  - Server code never touches client classes.
  - Stake-slot click paths hold up (shift-click, number keys, drag).
  - Wager payload values are validated on the server.
  - A wager fight end can't pay out twice.
  - Tournament and bank files are written atomically.
  - Reward commands don't run twice.
  - Spectator restore works after a stop, crash or relog.
  - Ban picks are validated by Eden.
  - Duels never takes inventories: the backup holds only position, mode and vitals, and rentals are Eden's.
- **Limitations:**
  - Static review only.
  - Vanilla behavior is cited from 1.21.1 Mojang-mapped sources and was not decompiled again.
  - Not checked on the live server: the online-mode and proxy setup (H-2), who holds `duels_ld.tournament.admin` (H-1), and whether legacy JSON files still exist (M-4).
