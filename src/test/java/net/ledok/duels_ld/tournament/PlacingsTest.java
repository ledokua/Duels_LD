package net.ledok.duels_ld.tournament;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PlacingsTest {
    private static List<UUID> players(int n) {
        List<UUID> out = new ArrayList<>();
        for (int i = 0; i < n; i++) out.add(new UUID(0, i + 1));
        return out;
    }

    /** Plays a series: the given round winners (sides) in order, then completes it for the side with more wins. */
    private static void play(Bracket b, Series s, int... roundWinners) {
        int a = 0;
        int c = 0;
        for (int w : roundWinners) {
            Series.RoundRecord r = new Series.RoundRecord();
            r.number = s.rounds.size() + 1;
            r.winner = w;
            s.rounds.add(r);
            if (w == Series.SIDE_A) a++;
            else c++;
        }
        s.scoreA = a;
        s.scoreB = c;
        b.complete(s, a > c ? Series.SIDE_A : Series.SIDE_B, "win");
    }

    private static Bracket four() {
        return Bracket.seed(players(4), 1);
    }

    @Test
    void notReadyUntilBothSemifinalsAreDone() {
        Bracket b = four();
        play(b, b.semifinals().get(0), Series.SIDE_A, Series.SIDE_A);
        assertFalse(Placings.third(b, Set.of(), TournamentSettings.ThirdPlace.ROUNDS_THEN_MATCH).ready());
    }

    @Test
    void betterRoundRecordIsThirdWithoutAMatch() {
        Bracket b = four();
        Series s1 = b.semifinals().get(0);
        Series s2 = b.semifinals().get(1);
        play(b, s1, Series.SIDE_A, Series.SIDE_A);                  // s1.b loses 0–2
        play(b, s2, Series.SIDE_A, Series.SIDE_B, Series.SIDE_A);   // s2.b loses 1–2
        Placings.Third t = Placings.third(b, Set.of(), TournamentSettings.ThirdPlace.ROUNDS_THEN_MATCH);
        assertTrue(t.ready());
        assertFalse(t.needsMatch());
        assertEquals(s2.b, t.third());
        assertEquals(s1.b, t.fourth());
        assertEquals("rounds", t.how());
        assertEquals(new Placings.Record(1, 2), Placings.record(b, s2.b));
    }

    @Test
    void tiedRecordsPlayAMatchUnlessRoundsOnly() {
        Bracket b = four();
        Series s1 = b.semifinals().get(0);
        Series s2 = b.semifinals().get(1);
        play(b, s1, Series.SIDE_B, Series.SIDE_A, Series.SIDE_A);   // s1.b loses 1–2
        play(b, s2, Series.SIDE_A, Series.SIDE_B, Series.SIDE_A);   // s2.b loses 1–2
        Placings.Third t = Placings.third(b, Set.of(), TournamentSettings.ThirdPlace.ROUNDS_THEN_MATCH);
        assertTrue(t.needsMatch());
        Placings.Third shared = Placings.third(b, Set.of(), TournamentSettings.ThirdPlace.ROUNDS);
        assertTrue(shared.shared());
        assertFalse(shared.needsMatch());

        // The match is played: its winner is 3rd, and the bracket's normal flow handles it.
        Series m = b.openThird(t.matchA(), t.matchB());
        assertSame(m, b.find(Bracket.THIRD_ID));
        assertSame(m, b.current(t.matchA()));
        assertTrue(b.ready().contains(m));
        assertNull(b.next(m));
        play(b, m, Series.SIDE_B, Series.SIDE_B);
        Placings.Third after = Placings.third(b, Set.of(), TournamentSettings.ThirdPlace.ROUNDS_THEN_MATCH);
        assertEquals(m.b, after.third());
        assertEquals(m.a, after.fourth());
        assertEquals("match", after.how());
        // The 3rd-place match doesn't count towards the round records.
        assertEquals(new Placings.Record(1, 2), Placings.record(b, m.b));
    }

    @Test
    void alwaysMatchIgnoresRecords() {
        Bracket b = four();
        play(b, b.semifinals().get(0), Series.SIDE_A, Series.SIDE_A);
        play(b, b.semifinals().get(1), Series.SIDE_A, Series.SIDE_B, Series.SIDE_A);
        assertTrue(Placings.third(b, Set.of(), TournamentSettings.ThirdPlace.MATCH).needsMatch());
    }

    @Test
    void aDisqualifiedLoserLeavesAWalkover() {
        Bracket b = four();
        Series s1 = b.semifinals().get(0);
        Series s2 = b.semifinals().get(1);
        play(b, s1, Series.SIDE_A, Series.SIDE_A);
        play(b, s2, Series.SIDE_A, Series.SIDE_A);
        Placings.Third t = Placings.third(b, Set.of(s1.b), TournamentSettings.ThirdPlace.ROUNDS_THEN_MATCH);
        assertEquals(s2.b, t.third());
        assertNull(t.fourth());
        assertEquals("walkover", t.how());
    }

    @Test
    void twoPlayersHaveNoThirdPlace() {
        Bracket b = Bracket.seed(players(2), 1);
        Placings.Third t = Placings.third(b, Set.of(), TournamentSettings.ThirdPlace.ROUNDS_THEN_MATCH);
        assertTrue(t.ready());
        assertNull(t.third());
        assertFalse(t.needsMatch());
    }

    @Test
    void semifinalCantBeReopenedOnceThirdMatchStarted() {
        Bracket b = four();
        Series s1 = b.semifinals().get(0);
        Series s2 = b.semifinals().get(1);
        play(b, s1, Series.SIDE_B, Series.SIDE_A, Series.SIDE_A);
        play(b, s2, Series.SIDE_A, Series.SIDE_B, Series.SIDE_A);
        Series m = b.openThird(s1.b, s2.b);
        assertTrue(b.canReopen(s1));
        m.status = Series.Status.IN_PROGRESS;
        assertFalse(b.canReopen(s1));
    }
}
