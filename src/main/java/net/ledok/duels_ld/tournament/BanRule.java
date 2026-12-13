package net.ledok.duels_ld.tournament;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Kit bans across the rounds of one series (1.17.0, LeDok 2026-12-13). Per round (carry-over off): each round starts
 * with nothing banned. Carry-over (on by default): every ban stays for the rest of the series, for both players, and
 * at least {@link #MIN_LEFT} kits always stay. Pure, unit tested.
 */
public final class BanRule {
    /** Kits that must stay pickable after this round's bans (carry-over). */
    public static final int MIN_LEFT = 3;

    private BanRule() {
    }

    /**
     * This round's bans per player. Carry-over: min(bansPerPlayer, floor((allowedNow − 3) / 2)), never below 0, so
     * both players banning different kits still leaves 3. Per round: bansPerPlayer.
     */
    public static int bansThisRound(int bansPerPlayer, int allowedNow, boolean carryOver) {
        int perPlayer = Math.max(0, bansPerPlayer);
        if (!carryOver) return perPlayer;
        return Math.max(0, Math.min(perPlayer, (allowedNow - MIN_LEFT) / 2));
    }

    /** Kits banned before this round: carry-over keeps the series' list, per round starts empty. */
    public static Set<String> atRoundStart(Set<String> lockedSoFar, boolean carryOver) {
        return carryOver ? new LinkedHashSet<>(lockedSoFar) : new LinkedHashSet<>();
    }

    /**
     * Adds this round's bans to {@code locked} and returns the kits that were newly banned (in order, no repeats).
     * When that would leave no kit of {@code all}, this round's bans are dropped instead (an empty list).
     */
    public static List<String> apply(Set<String> locked, Collection<List<String>> roundBans, Collection<String> all) {
        Set<String> before = new LinkedHashSet<>(locked);
        List<String> added = new ArrayList<>();
        for (List<String> bans : roundBans) {
            for (String kit : bans) {
                if (!before.contains(kit) && !added.contains(kit)) added.add(kit);
            }
        }
        List<String> left = new ArrayList<>(all);
        left.removeAll(before);
        left.removeAll(added);
        if (left.isEmpty()) return List.of();
        locked.addAll(added);
        return added;
    }

    /** The kits still pickable: all minus the locked ones, in the original order. */
    public static List<String> allowed(Collection<String> all, Set<String> locked) {
        List<String> out = new ArrayList<>(all);
        out.removeAll(locked);
        return out;
    }
}
