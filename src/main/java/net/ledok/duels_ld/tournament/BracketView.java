package net.ledok.duels_ld.tournament;

import com.google.gson.Gson;

import java.util.ArrayList;
import java.util.List;

/**
 * What the bracket screen shows, built on the server for one viewer and sent as JSON
 * ({@link net.ledok.duels_ld.tournament.net.BracketSyncPayload}). Plain fields only: the client reads it with
 * {@link #fromJson}. Names are already resolved; statuses are the {@link Series.Status} names.
 */
public final class BracketView {
    private static final Gson GSON = new Gson();

    public String tournamentId = "";
    public String name = "";
    /** {@link Tournament.State} name. */
    public String state = "";
    public int bestOf;
    public boolean auto;
    public boolean paused;
    /** The viewer may use the staff actions. */
    public boolean staff;
    /** The viewer's UUID as a string ("My Match"). */
    public String viewer = "";
    public String champion = "";
    public int entrants;
    /** Open tournaments for the header switcher (this one included); shown when there are two or more. */
    public List<Choice> tournaments = new ArrayList<>();
    /** Arenas resting after an Auto-Mode match. */
    public List<ArenaBreak> breaks = new ArrayList<>();
    /** rounds.get(r).get(i): round r (0 = first), pairing i from the top. Empty before the bracket is seeded. */
    public List<List<Match>> rounds = new ArrayList<>();
    /** The 3rd-place match (id "p3"), drawn under the final; null when none is played. */
    public Match thirdPlace;
    /** At the finish: places 1–4 (a shared 3rd shows two entries with place 3). */
    public List<Placing> placings = new ArrayList<>();
    /** How 3rd was decided: rounds, match, walkover, shared, or "". */
    public String thirdHow = "";

    public static final class Choice {
        public String id = "";
        public String name = "";
        /** {@link Tournament.State} name. */
        public String state = "";
    }

    public static final class Placing {
        public int place;
        public String name = "";
        public String uuid = "";
        /** Rounds won–lost over the whole tournament, e.g. "7–3". */
        public String record = "";
    }

    public static final class ArenaBreak {
        public String arena = "";
        public int secondsLeft;
        /** The pairing Auto-Mode starts next ("" = none known). */
        public String nextSeries = "";
    }

    public static final class Match {
        public String id = "";
        public int round;
        public int index;
        public Side a = new Side();
        public Side b = new Side();
        /** {@link Series.Status} name: WAITING, PENDING, CONFIRMING, PICKING, IN_PROGRESS, COMPLETED. */
        public String status = "";
        /** 0 none, 1 side A, 2 side B, 3 nobody (both out). */
        public int winner;
        /** How it was decided: bye, win, forfeit, award, double_forfeit, voided. */
        public String reason = "";
        /** While IN_PROGRESS: the round being fought (1-based). */
        public int liveRound;
        /** While CONFIRMING: seconds left of the ready check. */
        public int readySecondsLeft;
        public String arena = "";
        /** While running: players watching it (1.17.0). */
        public int spectators;
        /** Staff may restart it (spec §3's lock: false once the winner started the next match). */
        public boolean canRestart;
    }

    public static final class Side {
        /** "" = empty slot (TBD) unless {@link #bye}. */
        public String name = "";
        public String uuid = "";
        public boolean bye;
        /** Withdrew or disqualified. */
        public boolean out;
        public int score;
        /** This player's rounds won–lost over the whole tournament ("" for empty slots and BYEs). */
        public String record = "";
        /** In a running round: the kit's class name ("paladin_holy") and an item id for its icon; "" = none. */
        public String kit = "";
        public String kitIcon = "";
        /** 1.17.0: the icon stack as JSON ({@link RewardItems}: the spell book with its look); "" = use {@link #kitIcon}. */
        public String kitIconStack = "";
    }

    public String toJson() {
        return GSON.toJson(this);
    }

    public static BracketView fromJson(String json) {
        BracketView v = GSON.fromJson(json, BracketView.class);
        return v == null ? new BracketView() : v;
    }
}
