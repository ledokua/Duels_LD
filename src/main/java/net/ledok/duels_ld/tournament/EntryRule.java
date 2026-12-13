package net.ledok.duels_ld.tournament;

import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * LeDok 2026-12-13: a player is in at most one tournament that isn't finished. Joining another is refused until they
 * are out of the first (withdrawn, knocked out, or it is over). Pure, unit tested.
 */
public final class EntryRule {
    private EntryRule() {
    }

    /**
     * Still in: signed up, not withdrawn, the tournament isn't over, and not knocked out. Semifinalists count as in
     * until the end (the 3rd-place match may still be played), unless they forfeited.
     */
    public static boolean isStillIn(Tournament t, UUID player) {
        if (t.state.isOver() || !t.isEntered(player) || t.withdrawn.contains(player)) return false;
        if (t.bracket == null) return true;
        if (t.bracket.current(player) != null) return true;
        for (Series s : t.bracket.semifinals()) {
            if (s.has(player) && !s.isForfeit(s.sideOf(player))) return true;
        }
        return false;
    }

    /** The tournament (not over) the player is still in, or null. The oldest wins if there are somehow two. */
    @Nullable
    public static Tournament holding(Iterable<Tournament> all, UUID player) {
        Tournament found = null;
        for (Tournament t : all) {
            if (isStillIn(t, player) && (found == null || t.createdAt < found.createdAt)) found = t;
        }
        return found;
    }

    /** The other tournament that keeps the player from entering {@code target}, or null when they may. */
    @Nullable
    public static Tournament blocking(Iterable<Tournament> all, UUID player, Tournament target) {
        for (Tournament t : all) {
            if (t != target && !t.id.equals(target.id) && isStillIn(t, player)) return t;
        }
        return null;
    }
}
