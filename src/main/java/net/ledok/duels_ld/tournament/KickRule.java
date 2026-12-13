package net.ledok.duels_ld.tournament;

import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * Staff removing a player from a tournament (1.15.0, LeDok 2026-12-13): what a kick does in each state, the
 * per-tournament block list ("can't rejoin"), and the status shown on the panel's entrant list. Pure, unit tested.
 */
public final class KickRule {
    private KickRule() {
    }

    public enum Outcome {
        /** DRAFT / REGISTRATION: the entry is removed (as {@code leave}). */
        REMOVE,
        /** After registration closed: a technical loss of the current pairing (as {@code dq}), and withdrawn. */
        FORFEIT,
        /** Already out of a running tournament: nothing to forfeit, only the block is added. */
        BLOCK_ONLY,
        /** Refused: the tournament is over. */
        OVER,
        /** Refused: not signed up. */
        NOT_ENTERED,
        /** Refused: already out, and no block asked for (or already blocked). */
        ALREADY_OUT
    }

    public static Outcome decide(Tournament t, UUID player, boolean block) {
        if (t.state.isOver()) return Outcome.OVER;
        if (!t.isEntered(player)) return Outcome.NOT_ENTERED;
        if (t.state == Tournament.State.DRAFT || t.state == Tournament.State.REGISTRATION) return Outcome.REMOVE;
        if (EntryRule.isStillIn(t, player)) return Outcome.FORFEIT;
        return block && !isBanned(t, player) ? Outcome.BLOCK_ONLY : Outcome.ALREADY_OUT;
    }

    public static boolean isBanned(Tournament t, UUID player) {
        return ban(t, player) != null;
    }

    @Nullable
    public static Tournament.Ban ban(Tournament t, UUID player) {
        for (Tournament.Ban b : t.banned) {
            if (player.equals(b.id)) return b;
        }
        return null;
    }

    /** Adds the player to the block list; false when they were on it already. */
    public static boolean block(Tournament t, UUID player, String name, long at, String by, String reason) {
        if (isBanned(t, player)) return false;
        t.banned.add(new Tournament.Ban(player, name, at, by, reason == null ? "" : reason));
        return true;
    }

    /** Takes the player off the block list; false when they weren't on it. */
    public static boolean unblock(Tournament t, UUID player) {
        return t.banned.removeIf(b -> player.equals(b.id));
    }

    /** A blocked player by name (case-insensitive), or null. */
    @Nullable
    public static Tournament.Ban bannedByName(Tournament t, String name) {
        for (Tournament.Ban b : t.banned) {
            if (b.name != null && b.name.equalsIgnoreCase(name)) return b;
        }
        return null;
    }

    /** A signed-up player by name (case-insensitive), or null. */
    @Nullable
    public static Tournament.Entrant entrantByName(Tournament t, String name) {
        for (Tournament.Entrant e : t.entrants) {
            if (e.name != null && e.name.equalsIgnoreCase(name)) return e;
        }
        return null;
    }

    /** Queues the "you were removed" line for the player's next login (one per tournament: the newest wins). */
    public static void queueNotice(Tournament t, UUID player, String reason) {
        t.kickNotices.removeIf(n -> player.equals(n.player));
        t.kickNotices.add(new Tournament.KickNotice(player, reason == null ? "" : reason));
    }

    /** Takes the player's pending notice out, or null. */
    @Nullable
    public static Tournament.KickNotice takeNotice(Tournament t, UUID player) {
        for (Tournament.KickNotice n : t.kickNotices) {
            if (player.equals(n.player)) {
                t.kickNotices.remove(n);
                return n;
            }
        }
        return null;
    }

    /**
     * An entrant's status on the panel: "blocked", "withdrawn", "in_match" (ready check or fight), "out" (knocked
     * out), or "" (still in, waiting).
     */
    public static String status(Tournament t, UUID player) {
        if (isBanned(t, player)) return "blocked";
        if (t.withdrawn.contains(player)) return "withdrawn";
        if (t.bracket == null) return "";
        Series s = t.bracket.current(player);
        if (s != null && (s.status == Series.Status.CONFIRMING || s.status == Series.Status.PICKING
                || s.status == Series.Status.IN_PROGRESS)) {
            return "in_match";
        }
        return EntryRule.isStillIn(t, player) ? "" : "out";
    }
}
