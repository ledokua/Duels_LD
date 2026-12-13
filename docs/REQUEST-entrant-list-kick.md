# Request: see registered players and remove them (LeDok, 2026-12-13)

**Status: built in Duels 1.15.0 (2026-12-13), not tested in game yet.** `kick <player> [block] [reason]` /
`unblock <player>`, the admin panel's Players tab, `KickRule` + `KickRuleTest`. See CHANGELOG 1.15.0.

Relayed by MCP eden during the first live tournament (t2 "Перший турнір"). The Duels_LD session wasn't running.

## What happened

LeDok was entered twice by accident (the hub card / chat [Приєднатися]) and wanted to remove himself. There is no
staff way to remove an entrant during registration:
- `dq` only works while the tournament runs (`running()`), so it fails in REGISTRATION.
- `leave` is player-only. The workaround was `execute as LeDok run duel tournament leave` from the console, which only
  works while that player is online.
- The Moderation panel (`TournamentAdminPanel.entrantLines`) shows only names, max 30, with no actions.

## What LeDok wants

A screen where staff see every registered player and can kick one.

Suggested shape (ask LeDok if any matter):
- Moderation panel: the entrant list becomes a scrollable list (no 30 cap), one row per player: name, online/offline
  dot, and a [Remove] button (confirm step). Optional: a count "8 players · 6 online".
- Command twin: `/duel tournament [<id>] kick <player> [reason]`, staff only, works for offline players
  (by UUID from the entrant list; suggestions = entrants).
- In DRAFT/REGISTRATION: removes the entry (same as `leave`). After registration closed: same as `dq` (technical loss
  of the current pairing).
- The removed player gets a chat message (and maybe mail if offline): «Вас прибрано з турніру %s.» + reason.
- Staff audit entry (`audit(...)`, `EdenBridge.staffAudit` "tournament.kick").
- Optional: a "can't rejoin" flag so a kicked player can't just click [Приєднатися] again (a `banned` set per tournament).
- Lang keys in en_us + uk_ua.
