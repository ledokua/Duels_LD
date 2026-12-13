package net.ledok.duels_ld.tournament;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Places 2–4 (LeDok 2026-12-13): 2nd is the final's loser; 3rd and 4th go to the two semifinal losers by their round
 * record over the whole tournament (rounds won minus rounds lost, then rounds won), with a 3rd-place match only on a
 * tie (setting {@code thirdPlace}). BYEs, forfeits and staff awards count no rounds. Pure: computed from the bracket.
 */
public final class Placings {
    private Placings() {
    }

    /** Rounds won and lost by one player in the main bracket (the 3rd-place match not counted). */
    public record Record(int won, int lost) {
        public int diff() {
            return won - lost;
        }

        /** Better record first: higher diff, then more rounds won. */
        public int compareTo(Record o) {
            return diff() != o.diff() ? Integer.compare(o.diff(), diff()) : Integer.compare(o.won, won);
        }

        @Override
        public String toString() {
            return won + "–" + lost;
        }
    }

    /**
     * Where 3rd/4th stand. {@code ready} false: a semifinal is still open. {@code matchA/B} set: a 3rd-place match
     * decides (it may already be in {@link Bracket#third}). {@code shared}: rounds-only with a full tie, both are 3rd.
     */
    public record Third(boolean ready, @Nullable UUID third, @Nullable UUID fourth, boolean shared,
                        @Nullable UUID matchA, @Nullable UUID matchB, String how) {
        public boolean needsMatch() {
            return matchA != null && matchB != null;
        }
    }

    public static Record record(Bracket b, UUID player) {
        int won = 0;
        int lost = 0;
        for (List<Series> round : b.rounds) {
            for (Series s : round) {
                int side = s.sideOf(player);
                if (side == Series.NONE) continue;
                for (Series.RoundRecord r : s.rounds) {
                    if (r.winner == side) won++;
                    else if (r.winner == Series.other(side)) lost++;
                }
            }
        }
        return new Record(won, lost);
    }

    /** The semifinal losers who can still be placed (real players, not withdrawn or disqualified). */
    static List<UUID> semifinalLosers(Bracket b, Collection<UUID> out) {
        List<UUID> losers = new ArrayList<>();
        for (Series s : b.semifinals()) {
            if (!s.isCompleted() || (s.winner != Series.SIDE_A && s.winner != Series.SIDE_B)) continue;
            int side = Series.other(s.winner);
            UUID loser = s.player(side);
            if (loser == null || s.isBye(side) || s.isForfeit(side) || out.contains(loser)) continue;
            losers.add(loser);
        }
        return losers;
    }

    public static Third third(Bracket b, Collection<UUID> out, TournamentSettings.ThirdPlace mode) {
        List<Series> semis = b.semifinals();
        if (semis.isEmpty()) return new Third(true, null, null, false, null, null, "");
        for (Series s : semis) {
            if (!s.isCompleted()) return new Third(false, null, null, false, null, null, "");
        }
        // A 3rd-place match already played or running decides.
        Series m = b.third;
        if (m != null) {
            if (!m.isCompleted()) return new Third(true, null, null, false, m.a, m.b, "match");
            UUID w = m.winnerPlayer();
            UUID l = w == null ? null : m.player(Series.other(m.winner));
            if (l != null && (m.isForfeit(Series.other(m.winner)) || out.contains(l))) l = null;
            return new Third(true, w, l, false, null, null, "match");
        }
        List<UUID> losers = semifinalLosers(b, out);
        if (losers.isEmpty()) return new Third(true, null, null, false, null, null, "");
        if (losers.size() == 1) return new Third(true, losers.get(0), null, false, null, null, "walkover");
        UUID a = losers.get(0);
        UUID c = losers.get(1);
        if (mode == TournamentSettings.ThirdPlace.MATCH) return new Third(true, null, null, false, a, c, "match");
        int cmp = record(b, a).compareTo(record(b, c));
        if (cmp < 0) return new Third(true, a, c, false, null, null, "rounds");
        if (cmp > 0) return new Third(true, c, a, false, null, null, "rounds");
        if (mode == TournamentSettings.ThirdPlace.ROUNDS) return new Third(true, a, c, true, null, null, "shared");
        return new Third(true, null, null, false, a, c, "match");
    }

    /** The final's loser, if a real player who wasn't disqualified. */
    @Nullable
    public static UUID second(Bracket b, Collection<UUID> out) {
        Series f = b.finalSeries();
        if (!f.isCompleted() || (f.winner != Series.SIDE_A && f.winner != Series.SIDE_B)) return null;
        int side = Series.other(f.winner);
        UUID p = f.player(side);
        return p == null || f.isBye(side) || f.isForfeit(side) || out.contains(p) ? null : p;
    }
}
