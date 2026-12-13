package net.ledok.duels_ld.tournament;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * One pairing of the bracket: side A against side B, best of N rounds.
 *
 * <p>A side is TBD (no player yet, not a BYE), a BYE, or a player. A player who withdrew or was disqualified stays on
 * the side (the bracket still shows the name) with {@code forfeit} set, and counts as out like a BYE.
 */
public final class Series {
    public enum Status {
        /** At least one side is still TBD. */
        WAITING,
        /** Both sides are players and the series can be started. */
        PENDING,
        /** The 60 s ready check is running. */
        CONFIRMING,
        /** Bans and picks. */
        PICKING,
        /** A round is being fought (or the arena is being prepared between rounds). */
        IN_PROGRESS,
        COMPLETED
    }

    public static final int NONE = 0;
    public static final int SIDE_A = 1;
    public static final int SIDE_B = 2;
    /** Both sides were out: a BYE goes on. */
    public static final int NOBODY = 3;

    public String id;
    public int round;
    public int index;

    @Nullable public UUID a;
    @Nullable public UUID b;
    public boolean byeA;
    public boolean byeB;
    public boolean forfeitA;
    public boolean forfeitB;

    public Status status = Status.WAITING;
    public int scoreA;
    public int scoreB;
    /** {@link #NONE}, {@link #SIDE_A}, {@link #SIDE_B} or {@link #NOBODY}. */
    public int winner = NONE;
    /** How it was decided: bye, win, forfeit, award, double_forfeit. */
    public String reason = "";
    /** The arena while it runs (and the last one it ran in). */
    public String arena = "";
    /** One entry per fought round (kept for the bracket and the combat log links). */
    public List<RoundRecord> rounds = new ArrayList<>();

    /** A fought round: who won and how, and its combat log record. */
    public static final class RoundRecord {
        public int number;
        public int winner;
        public String reason = "";
        public String combatRecord = "";
        public String pickA = "";
        public String pickB = "";
        public List<String> bansA = new ArrayList<>();
        public List<String> bansB = new ArrayList<>();
    }

    public Series() {
    }

    Series(int round, int index) {
        this.round = round;
        this.index = index;
        this.id = idOf(round, index);
    }

    public static String idOf(int round, int index) {
        return "r" + (round + 1) + "s" + (index + 1);
    }

    @Nullable
    public UUID player(int side) {
        return side == SIDE_A ? a : side == SIDE_B ? b : null;
    }

    public boolean isBye(int side) {
        return side == SIDE_A ? byeA : byeB;
    }

    public boolean isForfeit(int side) {
        return side == SIDE_A ? forfeitA : forfeitB;
    }

    /** A player or a BYE is on this side. */
    public boolean isKnown(int side) {
        return isBye(side) || player(side) != null;
    }

    /** A BYE, or a player who withdrew or was disqualified. */
    public boolean isOut(int side) {
        return isBye(side) || isForfeit(side);
    }

    /** The side this player is on, or {@link #NONE}. */
    public int sideOf(UUID player) {
        if (player.equals(a)) return SIDE_A;
        if (player.equals(b)) return SIDE_B;
        return NONE;
    }

    public boolean has(UUID player) {
        return sideOf(player) != NONE;
    }

    public boolean isCompleted() {
        return status == Status.COMPLETED;
    }

    /** Both sides are players still in, so it can be played. */
    public boolean isPlayable() {
        return a != null && b != null && !isOut(SIDE_A) && !isOut(SIDE_B);
    }

    /** Started: past PENDING (ready check, picks, fighting or done). */
    public boolean isStarted() {
        return status != Status.WAITING && status != Status.PENDING;
    }

    @Nullable
    public UUID winnerPlayer() {
        return winner == SIDE_A || winner == SIDE_B ? player(winner) : null;
    }

    public static int other(int side) {
        return side == SIDE_A ? SIDE_B : SIDE_A;
    }
}
