package net.ledok.duels_ld.tournament;

import java.util.ArrayList;
import java.util.List;

/**
 * When registration reminders go out: 60, 15 and 5 minutes before the start. Only thresholds still ahead when
 * registration opened count (opened 10 min before the end: only the 5-min one). Pure, unit tested.
 */
public final class NoticeTimes {
    /** Minutes before the start, largest first. */
    public static final int[] REMINDERS = {60, 15, 5};

    private NoticeTimes() {
    }

    /** Thresholds that are no longer ahead at opening (they never fire). None without a start time. */
    public static List<Integer> passedAtOpen(long startsAt, long now) {
        List<Integer> out = new ArrayList<>();
        if (startsAt <= 0) return out;
        for (int m : REMINDERS) {
            if (startsAt - now <= m * 60_000L) out.add(m);
        }
        return out;
    }

    /**
     * Thresholds reached and not sent yet. Several at once (after a restart or lag) send one reminder; all of them
     * are then marked as sent.
     */
    public static List<Integer> due(List<Integer> sent, long startsAt, long now) {
        List<Integer> out = new ArrayList<>();
        if (startsAt <= 0 || now >= startsAt) return out;
        for (int m : REMINDERS) {
            if (!sent.contains(m) && startsAt - now <= m * 60_000L) out.add(m);
        }
        return out;
    }
}
