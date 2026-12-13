package net.ledok.duels_ld.tournament;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The runtime state of one tournament series in the arena, attached to its {@code ActiveDuel}. The duel's player 1
 * is the series' side A, player 2 side B. Lives only in memory: after a crash the series is set back to PENDING
 * (nothing was decided) and the players are restored from their backups at login.
 */
public final class TournamentRound {
    public enum Phase { BANS, PICKS, COUNTDOWN, FIGHT }

    public final String tournamentId;
    public final String seriesId;
    public final TournamentSettings settings;
    public final UUID sideA;
    public final UUID sideB;

    /** The round being played, 1-based (replays keep the number). */
    public int round = 1;
    public int scoreA;
    public int scoreB;
    /** Double KOs / full ties replayed in a row. */
    public int replaysInRow;
    public Phase phase = Phase.COUNTDOWN;
    /** When the ban or pick phase ends (ms). */
    public long phaseEndsAt;
    public boolean overtime;
    /** Kits (Eden rental presets) are used: tournament kits and Eden's rental are available. */
    public boolean kits;

    /** Set once the series is decided: the next endDuel is the real end, not a round end. */
    public boolean finishing;
    /** Series result for the real end: 1 = side A, 2 = side B, 3 = nobody (both out). */
    public int resultSide;
    public String resultReason = "";

    public final Map<UUID, List<String>> bans = new HashMap<>();
    public final Set<UUID> bansDone = new HashSet<>();
    /**
     * Kits nobody may pick: this round's bans, or (carry-over) every ban of the series so far. One TournamentRound
     * lives for one series, so nothing leaks into the next one.
     */
    public final Set<String> banned = new java.util.LinkedHashSet<>();
    /** Bans per player in the current round (carry-over may lower it to keep 3 kits). */
    public int bansThisRound;
    /** Server tick of each fighter's lethal hit this round (double KO = same tick). */
    public final Map<UUID, Integer> deathTick = new HashMap<>();
    /** Damage dealt by each fighter when the round began (the match total keeps growing). */
    public final Map<UUID, Float> damageAtStart = new HashMap<>();
    /** Finished rounds for the bracket. */
    public final List<Series.RoundRecord> records = new ArrayList<>();
    /** The current round's bans and picks, until the round ends. */
    @org.jetbrains.annotations.Nullable public Series.RoundRecord pendingRecord;

    public TournamentRound(String tournamentId, String seriesId, TournamentSettings settings, UUID sideA, UUID sideB) {
        this.tournamentId = tournamentId;
        this.seriesId = seriesId;
        this.settings = settings;
        this.sideA = sideA;
        this.sideB = sideB;
    }

    /** Max health set from the tournament level (spec: fixed HP mode; always under "No progression"). */
    public boolean levelSync() {
        return settings.hpMode == TournamentSettings.HpMode.FIXED;
    }

    /** The skill tree stays with the rental (only "Own progression" with the tree on). */
    public boolean keepSkillTree() {
        return settings.progression == TournamentSettings.Progression.OWN && settings.includeSkillTree;
    }

    public int score(int side) {
        return side == Series.SIDE_A ? scoreA : scoreB;
    }

    public void addWin(int side) {
        if (side == Series.SIDE_A) scoreA++;
        else if (side == Series.SIDE_B) scoreB++;
    }

    /** Side of a winner who reached the needed round wins, or 0. */
    public int seriesWinner() {
        int need = settings.winsNeeded();
        if (scoreA >= need) return Series.SIDE_A;
        if (scoreB >= need) return Series.SIDE_B;
        return 0;
    }

    public int sideOf(UUID player) {
        return player.equals(sideA) ? Series.SIDE_A : player.equals(sideB) ? Series.SIDE_B : 0;
    }

    public UUID player(int side) {
        return side == Series.SIDE_A ? sideA : sideB;
    }
}
