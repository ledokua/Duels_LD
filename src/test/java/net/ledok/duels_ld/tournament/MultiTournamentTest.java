package net.ledok.duels_ld.tournament;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Several tournaments at once: the one-per-player rule, runtime keys, reminder times, time text. */
class MultiTournamentTest {
    private static UUID p(int i) {
        return new UUID(0, i);
    }

    private static Tournament tournament(String id, long createdAt, Tournament.State state, int... players) {
        Tournament t = new Tournament(id);
        t.createdAt = createdAt;
        t.state = state;
        for (int i : players) t.entrants.add(new Tournament.Entrant(p(i), "p" + i, createdAt));
        return t;
    }

    @Test
    void seriesKeysDifferPerTournament() {
        assertEquals("t1/r1s1", SeriesKey.of("t1", "r1s1"));
        assertNotEquals(SeriesKey.of("t1", "r1s1"), SeriesKey.of("t2", "r1s1"));
        assertNotEquals(SeriesKey.of("t1", "p3"), SeriesKey.of("t12", "p3"));
    }

    @Test
    void registeredPlayerIsBlockedElsewhere() {
        Tournament a = tournament("t1", 1, Tournament.State.REGISTRATION, 1, 2);
        Tournament b = tournament("t2", 2, Tournament.State.REGISTRATION, 3);
        List<Tournament> all = List.of(a, b);
        assertSame(a, EntryRule.holding(all, p(1)));
        assertSame(a, EntryRule.blocking(all, p(1), b));
        assertNull(EntryRule.blocking(all, p(1), a)); // the same tournament never blocks itself
        assertNull(EntryRule.holding(all, p(9)));
        assertNull(EntryRule.blocking(all, p(9), b));
    }

    @Test
    void finishedCancelledAndWithdrawnDontBlock() {
        Tournament done = tournament("t1", 1, Tournament.State.FINISHED, 1);
        Tournament cancelled = tournament("t2", 2, Tournament.State.CANCELLED, 2);
        Tournament running = tournament("t3", 3, Tournament.State.RUNNING, 3, 4);
        running.withdrawn.add(p(3));
        Tournament target = tournament("t4", 4, Tournament.State.REGISTRATION);
        List<Tournament> all = List.of(done, cancelled, running, target);
        for (int i = 1; i <= 3; i++) assertNull(EntryRule.blocking(all, p(i), target), "player " + i);
        assertSame(running, EntryRule.blocking(all, p(4), target));
    }

    @Test
    void knockedOutPlayerIsFreeButSemifinalistsStayIn() {
        List<UUID> players = new ArrayList<>();
        for (int i = 1; i <= 8; i++) players.add(p(i));
        Tournament t = tournament("t1", 1, Tournament.State.RUNNING, 1, 2, 3, 4, 5, 6, 7, 8);
        t.bracket = Bracket.seed(players, 7);
        // Round 1: side A wins every pairing.
        List<UUID> losers = new ArrayList<>();
        for (Series s : t.bracket.rounds.get(0)) {
            losers.add(s.b);
            t.bracket.complete(s, Series.SIDE_A, "win");
        }
        for (UUID loser : losers) assertFalse(EntryRule.isStillIn(t, loser));
        // Semifinals: the losers may still play for 3rd, so they stay in until the end.
        for (Series s : t.bracket.semifinals()) {
            UUID loser = s.b;
            t.bracket.complete(s, Series.SIDE_A, "win");
            assertTrue(EntryRule.isStillIn(t, loser));
        }
        t.state = Tournament.State.FINISHED;
        for (UUID id : players) assertFalse(EntryRule.isStillIn(t, id));
    }

    @Test
    void forfeitedSemifinalistIsOut() {
        List<UUID> players = List.of(p(1), p(2), p(3), p(4));
        Tournament t = tournament("t1", 1, Tournament.State.RUNNING, 1, 2, 3, 4);
        t.bracket = Bracket.seed(players, 3);
        Series semi = t.bracket.semifinals().get(0);
        UUID quitter = semi.a;
        t.bracket.forfeit(quitter);
        assertFalse(EntryRule.isStillIn(t, quitter));
    }

    @Test
    void remindersOnlyForThresholdsAheadAtOpening() {
        long now = 1_000_000_000L;
        long min = 60_000L;
        assertEquals(List.of(), NoticeTimes.passedAtOpen(0, now)); // no end time
        assertEquals(List.of(), NoticeTimes.passedAtOpen(now + 120 * min, now));
        assertEquals(List.of(60, 15), NoticeTimes.passedAtOpen(now + 10 * min, now)); // only the 5-min one left
        assertEquals(List.of(60), NoticeTimes.passedAtOpen(now + 60 * min, now));

        List<Integer> sent = new ArrayList<>(NoticeTimes.passedAtOpen(now + 10 * min, now));
        assertEquals(List.of(), NoticeTimes.due(sent, now + 10 * min, now + min));
        assertEquals(List.of(5), NoticeTimes.due(sent, now + 10 * min, now + 5 * min));
        // Several at once (after a restart): one reminder, all marked.
        assertEquals(List.of(60, 15, 5), NoticeTimes.due(new ArrayList<>(), now + 4 * min, now));
        assertEquals(List.of(), NoticeTimes.due(new ArrayList<>(), now, now)); // already started
    }

    @Test
    void timeText() {
        long min = 60_000L;
        assertEquals("h_min", TimeText.parts(135 * min).key());
        assertArrayEquals(new long[]{2, 15}, TimeText.parts(135 * min).args());
        assertEquals("min", TimeText.parts(45 * min).key());
        assertArrayEquals(new long[]{45}, TimeText.parts(45 * min - 30_000).args()); // rounds up
        assertEquals("d_h", TimeText.parts((27 * 60) * min).key());
        assertArrayEquals(new long[]{1, 3}, TimeText.parts((27 * 60) * min).args());
        assertEquals("h", TimeText.parts(120 * min).key());
        assertEquals("d", TimeText.parts(1440 * min).key());
        assertArrayEquals(new long[]{1}, TimeText.parts(0).args());
    }

    @Test
    void registrationMinutesIsValidated() {
        TournamentSettings s = new TournamentSettings();
        assertFalse(s.validate(6).contains("registration_minutes"));
        s.registrationMinutes = 10080;
        assertFalse(s.validate(6).contains("registration_minutes"));
        s.registrationMinutes = 10081;
        assertTrue(s.validate(6).contains("registration_minutes"));
        s.registrationMinutes = -1;
        assertTrue(s.validate(6).contains("registration_minutes"));
        s.registrationMinutes = 90;
        assertEquals(90, s.copy().registrationMinutes);
        assertNull(SettingsEditor.set(s, "registrationMinutes", "30"));
        assertEquals(30, s.registrationMinutes);
    }
}
