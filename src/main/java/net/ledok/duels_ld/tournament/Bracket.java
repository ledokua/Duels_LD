package net.ledok.duels_ld.tournament;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.UUID;

/**
 * A single-elimination bracket (spec §2). Pure logic, no Minecraft classes, so it is unit tested.
 *
 * <ul>
 *   <li>Size: the next power of two ≥ the number of players (at least 2).</li>
 *   <li>Seeding: players shuffled with the tournament's seed. BYEs go to first-round pairings spread over the bracket
 *       (bit-reversed pairing order), never two in one pairing.</li>
 *   <li>A pairing with a BYE or a forfeited player is decided at once ({@link #resolve()}); BYE against BYE sends a
 *       BYE on (cascade), so later rounds never stall.</li>
 * </ul>
 */
public final class Bracket {
    public int size;
    public List<List<Series>> rounds = new ArrayList<>();
    /**
     * The 3rd-place match (id {@value #THIRD_ID}) between the two semifinal losers, when one is played; it sits in the
     * final's round, after the final, and feeds nothing.
     */
    @Nullable public Series third;

    public static final String THIRD_ID = "p3";

    public Bracket() {
    }

    public static int sizeFor(int players) {
        int size = 2;
        while (size < players) {
            size <<= 1;
        }
        return size;
    }

    public static Bracket seed(List<UUID> players, long seed) {
        if (players.size() < 2) {
            throw new IllegalArgumentException("a bracket needs at least 2 players");
        }
        List<UUID> shuffled = new ArrayList<>(players);
        Collections.shuffle(shuffled, new Random(seed));

        Bracket bracket = new Bracket();
        bracket.size = sizeFor(shuffled.size());
        int roundCount = Integer.numberOfTrailingZeros(bracket.size);
        for (int r = 0, pairs = bracket.size / 2; r < roundCount; r++, pairs /= 2) {
            List<Series> round = new ArrayList<>(pairs);
            for (int i = 0; i < pairs; i++) {
                round.add(new Series(r, i));
            }
            bracket.rounds.add(round);
        }

        List<Series> first = bracket.rounds.get(0);
        int pairs = first.size();
        int byes = bracket.size - shuffled.size();
        boolean[] byePair = new boolean[pairs];
        int[] order = bitReversedOrder(pairs);
        for (int i = 0; i < byes; i++) {
            byePair[order[i]] = true;
        }
        int next = 0;
        for (int i = 0; i < pairs; i++) {
            Series s = first.get(i);
            s.a = shuffled.get(next++);
            if (byePair[i]) {
                s.byeB = true;
            } else {
                s.b = shuffled.get(next++);
            }
        }
        bracket.resolve();
        return bracket;
    }

    /** 0..n-1 (n a power of two) in bit-reversed order: 0, n/2, n/4, 3n/4, … — spreads picks evenly. */
    static int[] bitReversedOrder(int n) {
        int bits = Integer.numberOfTrailingZeros(n);
        int[] order = new int[n];
        for (int i = 0; i < n; i++) {
            order[i] = bits == 0 ? 0 : Integer.reverse(i) >>> (32 - bits);
        }
        return order;
    }

    public int roundCount() {
        return rounds.size();
    }

    public Series finalSeries() {
        return rounds.get(rounds.size() - 1).get(0);
    }

    public boolean isFinished() {
        return finalSeries().isCompleted();
    }

    /** The champion, or null while the final runs or when both finalists were out. */
    @Nullable
    public UUID champion() {
        Series f = finalSeries();
        return f.isCompleted() ? f.winnerPlayer() : null;
    }

    @Nullable
    public Series find(String id) {
        for (Series s : all()) {
            if (s.id.equalsIgnoreCase(id)) return s;
        }
        return null;
    }

    /** {@link #rounds} plus, when there is one, a last list holding only the 3rd-place match. */
    public List<List<Series>> roundsWithThird() {
        if (third == null) return rounds;
        List<List<Series>> out = new ArrayList<>(rounds);
        out.add(List.of(third));
        return out;
    }

    /** Every pairing, round by round, with the 3rd-place match last. */
    public List<Series> all() {
        List<Series> out = new ArrayList<>();
        for (List<Series> round : rounds) out.addAll(round);
        if (third != null) out.add(third);
        return out;
    }

    public boolean isThird(Series s) {
        return s == third;
    }

    /** The two semifinals, or an empty list when the bracket has fewer than 2 rounds. */
    public List<Series> semifinals() {
        return rounds.size() < 2 ? List.of() : rounds.get(rounds.size() - 2);
    }

    /** Creates the 3rd-place match for the two semifinal losers (PENDING). Replaces an old one that hadn't started. */
    public Series openThird(UUID a, UUID b) {
        Series s = new Series();
        s.id = THIRD_ID;
        s.round = rounds.size() - 1;
        s.index = 1;
        s.a = a;
        s.b = b;
        s.status = Series.Status.PENDING;
        third = s;
        return s;
    }

    /** The pairing the winner of {@code s} goes to, or null for the final. */
    @Nullable
    public Series next(Series s) {
        if (s == third) return null;
        return s.round + 1 < rounds.size() ? rounds.get(s.round + 1).get(s.index / 2) : null;
    }

    /** The two pairings that feed {@code s}, or an empty list in the first round. */
    public List<Series> feeders(Series s) {
        if (s == third) return semifinals();
        if (s.round == 0) return List.of();
        List<Series> prev = rounds.get(s.round - 1);
        return List.of(prev.get(s.index * 2), prev.get(s.index * 2 + 1));
    }

    /** The player's current pairing: the lowest one not completed that has them, or null (out, or champion). */
    @Nullable
    public Series current(UUID player) {
        for (Series s : all()) {
            if (!s.isCompleted() && s.has(player)) return s;
        }
        return null;
    }

    /** The lowest round that still has a pairing not completed, or -1 when finished. */
    public int currentRound() {
        for (int r = 0; r < rounds.size(); r++) {
            for (Series s : rounds.get(r)) {
                if (!s.isCompleted()) return r;
            }
        }
        return -1;
    }

    /** Pairings that can start: PENDING, lowest round first, top to bottom (spec §4's queue order). */
    public List<Series> ready() {
        List<Series> out = new ArrayList<>();
        for (Series s : all()) {
            if (s.status == Series.Status.PENDING && s.isPlayable()) out.add(s);
        }
        out.sort(Comparator.<Series>comparingInt(s -> s.round).thenComparingInt(s -> s.index));
        return out;
    }

    /**
     * Decides everything that needs no fight: a side out (BYE or forfeit) against a known side, and moves waiting
     * pairings with two players to PENDING. Repeats until nothing changes, so BYEs cascade.
     */
    public void resolve() {
        boolean changed = true;
        while (changed) {
            changed = false;
            for (Series s : all()) {
                if (s.isCompleted()) continue;
                boolean knownA = s.isKnown(Series.SIDE_A);
                boolean knownB = s.isKnown(Series.SIDE_B);
                boolean outA = s.isOut(Series.SIDE_A);
                boolean outB = s.isOut(Series.SIDE_B);
                if (outA && outB) {
                    finish(s, Series.NOBODY, s.byeA && s.byeB ? "bye" : "double_forfeit");
                    changed = true;
                } else if (outA && knownB) {
                    finish(s, Series.SIDE_B, s.byeA ? "bye" : "forfeit");
                    changed = true;
                } else if (outB && knownA) {
                    finish(s, Series.SIDE_A, s.byeB ? "bye" : "forfeit");
                    changed = true;
                } else if (s.status == Series.Status.WAITING && s.isPlayable()) {
                    s.status = Series.Status.PENDING;
                    changed = true;
                }
            }
        }
    }

    /** Records a decided series and moves its winner (or a BYE) into the next pairing, then resolves. */
    public void complete(Series s, int winner, String reason) {
        finish(s, winner, reason);
        resolve();
    }

    private void finish(Series s, int winner, String reason) {
        s.winner = winner;
        s.reason = reason;
        s.status = Series.Status.COMPLETED;
        Series next = next(s);
        // A next pairing already decided by staff (its slot was filled by hand) takes nothing from here.
        if (next == null || next.isCompleted()) return;
        boolean toA = s.index % 2 == 0;
        UUID player = s.winnerPlayer();
        if (toA) {
            next.a = player;
            next.byeA = player == null;
            next.forfeitA = false;
        } else {
            next.b = player;
            next.byeB = player == null;
            next.forfeitB = false;
        }
    }

    /**
     * The player withdrew or was disqualified: they lose their current pairing (now, or as soon as the opponent is
     * known). Returns the pairing, or null if they have none left.
     */
    @Nullable
    public Series forfeit(UUID player) {
        Series s = current(player);
        if (s == null) return null;
        if (s.sideOf(player) == Series.SIDE_A) {
            s.forfeitA = true;
        } else {
            s.forfeitB = true;
        }
        resolve();
        return s;
    }

    /**
     * Both players of a pairing are out at once (spec §6: neither accepted the ready check): a BYE goes on. Doing it
     * as two {@link #forfeit} calls would decide the pairing at the first one and move the second player on.
     */
    public void forfeitBoth(Series s) {
        if (s.isCompleted()) return;
        if (s.a != null) s.forfeitA = true;
        if (s.b != null) s.forfeitB = true;
        resolve();
    }

    /**
     * Spec §3's integrity rule: a pairing can be restarted or re-awarded only while its winner hasn't started the next
     * one.
     */
    public boolean canReopen(Series s) {
        // A semifinal's loser plays (or played) the 3rd-place match.
        if (third != null && semifinals().contains(s) && (third.isStarted() || third.isCompleted())) return false;
        Series next = next(s);
        if (next == null) return true;
        if (next.isStarted()) return false;
        // A BYE already carried on, or a cascade already decided the next pairing.
        return !next.isCompleted();
    }

    /**
     * Puts a pairing back to PENDING (score 0) and takes its winner out of the next one. Only when {@link #canReopen}.
     * Returns false otherwise.
     */
    public boolean reopen(Series s) {
        if (!canReopen(s)) return false;
        if (third != null && semifinals().contains(s)) third = null;
        Series next = next(s);
        if (next != null && s.isCompleted()) {
            if (s.index % 2 == 0) {
                next.a = null;
                next.byeA = false;
                next.forfeitA = false;
            } else {
                next.b = null;
                next.byeB = false;
                next.forfeitB = false;
            }
            next.status = Series.Status.WAITING;
        }
        // A restart gives a disqualified player their place back; disqualify again to undo that.
        s.forfeitA = false;
        s.forfeitB = false;
        s.winner = Series.NONE;
        s.reason = "";
        s.scoreA = 0;
        s.scoreB = 0;
        s.rounds.clear();
        s.status = Series.Status.WAITING;
        resolve();
        return true;
    }

    /**
     * Staff fill an empty (TBD) side by hand (spec §4's missing-opponent choices): with a player, or with null for a
     * BYE (the other side then advances). The pairings that would have fed that side are voided (completed, nobody
     * goes on), recursively, so nothing overwrites the slot later. Returns the voided pairings that had started (the
     * caller stops them), or null when the side isn't empty.
     */
    @Nullable
    public List<Series> fillEmpty(Series s, int side, @Nullable UUID player) {
        if (s == third || s.isCompleted() || s.isKnown(side)) return null;
        List<Series> started = new ArrayList<>();
        if (s.round > 0) {
            Series feeder = feeders(s).get(side == Series.SIDE_A ? 0 : 1);
            voidTree(feeder, started);
        }
        if (side == Series.SIDE_A) {
            s.a = player;
            s.byeA = player == null;
            s.forfeitA = false;
        } else {
            s.b = player;
            s.byeB = player == null;
            s.forfeitB = false;
        }
        resolve();
        return started;
    }

    private void voidTree(Series s, List<Series> started) {
        if (s.isCompleted()) return;
        if (s.round > 0) {
            for (Series f : feeders(s)) voidTree(f, started);
        }
        if (s.isStarted()) started.add(s);
        s.status = Series.Status.COMPLETED;
        s.winner = Series.NOBODY;
        s.reason = "voided";
    }

    /** Every player in the bracket. */
    public List<UUID> players() {
        List<UUID> out = new ArrayList<>();
        for (Series s : rounds.get(0)) {
            if (s.a != null) out.add(s.a);
            if (s.b != null) out.add(s.b);
        }
        return out;
    }
}
