# Ranked duels on rental builds (plan, 2026-11-18)

Brief: `~/Documents/Minestar/FallenEden/Issues/2026-11-18-ranked-duels-rental-BRIEF.md`.
Design: `~/Documents/Minestar/FallenEden/Balance/RENTAL-BUILDS.md` (sections 2, 3, 7, 8).

## Decisions (LeDok)
- 2026-11-09:
  - Ranked 1v1 and 2v2 always use rental builds.
  - Casual and wager duels keep the player's own gear.
  - Ratings are not reset.
  - Results record the loadout.
- 2026-11-18:
  - Every ranked fighter gets fixed level 25 (`falleneden:rental/25/<preset>`).
  - Players have 30 s to pick. Whoever hasn't picked gets the recommended preset for their skill-tree class.
  - The picker moves to Eden_LD, which owns rental, and Arenas and Duels both use it. One picker, not two.
  - The pick happens in the arena, with fighters frozen, before the countdown.

## Step 1: Eden_LD, the shared picker (built by the Duels_LD session; Eden_LD session not running)
Ported from Arenas 4.41.1 (`RentalPick`, `RentalSpells`, `SpellBooks`, `RunRentals.preview/recommendedClass`). The
look follows the Eden hub theme.

**Server API: `EdenRentalApi`**
- `Pick(kitId, spells)`
- `openPicker(player, PickerRequest)`
  - The request holds: level, title, the current pick, deadline (optional), `onPick`, `onClose`.
  - The kit list is built at the given level and carries:
    - the recommended class first
    - the spell choice, one spell per tier
    - the saved spell picks
- `closePicker(player)`
- `recommended(player, level)`: the recommended preset and its prefilled spells.
- `validate(player, level, pick)`: the pick checked against what that level allows.
- `begin(player, session, pick)`: the kit, then the spells are put in the lent book. The spells are retried once a
  second until Spell Engine reads them back (the 4.40.6 cache fix).

**Config: `rental.json`**
- New keys: `class_presets`, `spell_max_tier`, `spell_tiers` (default `[2, 3, 4]`).
- These replace Arenas' `rental_class_presets`, `rental_spell_max_tier` and `rental_spell_tiers` once Arenas
  migrates.

**Spell picks** are saved per player and preset (SavedData `eden_ld_rental_spells`).

**Client**
- The picker is a modal on a host canvas when one is registered. Arenas' lobby, through Eden's Arenas compat, is the
  host, so the lobby menu stays open.
- Otherwise the picker opens as its own screen. Duels uses that.
- It shows a deadline bar when the request has a deadline.

**Payloads**
- S2C `OpenRentalPicker`
- S2C `CloseRentalPicker`
- C2S `RentalPickerChoice(requestId, kitId, spells)`. The server checks it against the kit list it sent.

## Step 2: Duels_LD 1.8.0
**Ranked = matchmaking, not wager**, for both 1v1 and 2v2. Flow:
1. Match found.
2. Teleport and freeze, as today.
3. **Pick phase:**
   - Each fighter's picker opens at level 25.
   - It lasts up to 30 s, or ends once everyone has picked.
   - Fighters stay frozen, take no damage, and are silenced.
   - The bossbar shows "Pick your build" with the time left.
   - A player who closes the picker can reopen it with `/duel pick`, or with a chat link.
4. When the pick phase ends, everyone without a pick gets `recommended(player, 25)`.
5. `begin(player, "duels:<match id>", pick)` runs for each fighter, then the normal countdown starts.

If `begin` fails for a fighter, the match is cancelled without a result. Anyone already renting gets `end`, everyone
is restored, and both sides get a chat line.

The end paths (win, loss, draw, forfeit after the disconnect grace, server stop) all call
`EdenRentalApi.end(server, uuid)` for every fighter, online or not, after `restorePlayer`.
- A player who reconnects within the grace is still renting, so nothing changes for them.
- Eden ends any session left over on the next login, as crash safety.

**Records:**
- `DuelsApi.MatchRecord` gets `loadout` (the kit id, or "" for own gear).
- A balance log `world/duels_ld/rental_results.jsonl` gets one line per ranked match with:
  - mode
  - each fighter's kit, class, level and spells
  - winner
  - duration
  - damage dealt and taken per fighter (from the points tracker)

**Without Eden rental** (no Eden, or no presets at level 25): ranked runs with own gear as today, and the log says so.

**Lang:** en_us + uk_ua.

## Step 3: Arenas_LD (Arenas_LD session)
- Its lobby opens Eden's picker through `RentalProvider` (new default methods).
- Arenas drops its own `RentalPick` UI, `RentalSpells` and the three config keys.
- Eden's `ArenasRental` implements the new methods and registers the lobby screen as the picker host.
- Until Arenas migrates, Arenas 4.41.x keeps its own picker. Nothing breaks in between.

## Test
1. Duels dev server, with:
   - Eden 1.3.120
   - Kits_LD 0.3.1 plus the rental kits from Prism Server `config/kits_ld/kits/falleneden/rental/25/`
   - Pufferfish Skills plus Fallen Eden's class tree
   - Spell Engine and Wizards
2. Two clients:
   - 1v1: both pick; one picks, the other times out; a disconnect during the pick; a disconnect during the fight; a win.
   - Check that inventories come back exactly.
3. TEST and Client TEST through MCP eden (2 testers).
4. LeDok's OK.
5. Live and pack.
