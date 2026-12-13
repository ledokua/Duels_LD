> **Status 2026-12-13:** built in Duels 1.13.0, not tested in game. LeDok chose "rounds first, a match only on a tie"
> (setting `thirdPlace`) and per-place reward commands (Eden mail later). The arena picker is built as described here.

# Request: a fight for 3rd and 4th place (LeDok, 2026-12-13)

Relayed by the Eden_LD session. The Duels_LD session wasn't running when LeDok asked.

When the final ends, the two semifinal losers fight one more series. The winner is 3rd, the loser 4th.

Suggested defaults (ask LeDok if any matter):
- A per-tournament setting `thirdPlaceMatch`, default true, with a toggle in the Moderation panel.
- The same series format and settings as the final: kits, damage multiplier, HP, and fresh own-gear copies via
  `beginOwnCopy`.
- A semifinal loser who is offline, disqualified, or declines the ready check: the other one is 3rd without a fight.
- Fewer than 4 entrants, or a BYE that leaves only one semifinal loser: no match. That loser is 3rd.
- The tournament counts as finished (results, staff log, Eden event cards via `EdenEventsApi.changed`) only after
  this match.
- The bracket screen shows it as its own box under the final, labeled "3rd place" / «За 3-тє місце».
- Results and any per-place rewards list places 1–4.

No Eden changes are needed.

# Request 2: arena picker instead of a comma list (LeDok, 2026-12-13)

In the tournament settings, the "Арени" row is a text field («Через кому, порожньо = усі»). LeDok wants a dropdown with
search instead.

Suggested approach, with no VectorLib change:
- A `Dropdown` with `.searchable(true)` listing the 1v1-ready arenas (the server sends their ids and names with the
  panel data). Picking one adds it as a chip with ✕. Picked arenas drop out of the list.
- No chips means all arenas. Show that as a dim hint: «Усі арени, готові до 1v1» / "All 1v1-ready arenas".
- Chips wrap to more rows if needed. The saved value stays the same list of ids, so the stored settings don't change.
- An arena that is no longer ready or no longer exists stays as a red chip with a tooltip, so staff can see and remove it.
- The same picker could replace any other comma-separated id list in the panel, such as allowed kits.
