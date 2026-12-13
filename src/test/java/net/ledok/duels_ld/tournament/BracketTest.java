package net.ledok.duels_ld.tournament;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class BracketTest {
    private static List<UUID> players(int n) {
        List<UUID> out = new ArrayList<>();
        for (int i = 0; i < n; i++) out.add(new UUID(0, i + 1));
        return out;
    }

    @Test
    void sizeIsNextPowerOfTwo() {
        assertEquals(2, Bracket.sizeFor(2));
        assertEquals(4, Bracket.sizeFor(3));
        assertEquals(8, Bracket.sizeFor(5));
        assertEquals(8, Bracket.sizeFor(8));
        assertEquals(64, Bracket.sizeFor(33));
    }

    @Test
    void everyPlayerPlacedOnceAndNoByeAgainstBye() {
        for (int n = 2; n <= 70; n++) {
            for (long seed = 0; seed < 5; seed++) {
                Bracket b = Bracket.seed(players(n), seed);
                Set<UUID> seen = new HashSet<>();
                for (Series s : b.rounds.get(0)) {
                    assertFalse(s.byeA && s.byeB, "bye vs bye at n=" + n);
                    if (s.a != null) assertTrue(seen.add(s.a));
                    if (s.b != null) assertTrue(seen.add(s.b));
                }
                assertEquals(n, seen.size());
                assertEquals(Bracket.sizeFor(n), b.size);
            }
        }
    }

    @Test
    void byesAdvanceAtOnceAndSpreadOverBothHalves() {
        Bracket b = Bracket.seed(players(5), 42); // 8 slots, 3 byes
        long byeWins = b.rounds.get(0).stream().filter(s -> "bye".equals(s.reason)).count();
        assertEquals(3, byeWins);
        // Spread: the top half and the bottom half each get at least one bye.
        List<Series> first = b.rounds.get(0);
        assertTrue(first.subList(0, 2).stream().anyMatch(s -> s.byeB));
        assertTrue(first.subList(2, 4).stream().anyMatch(s -> s.byeB));
        // Exactly one real first-round match.
        assertEquals(1, b.ready().stream().filter(s -> s.round == 0).count());
    }

    @Test
    void twoPlayersMakeOnlyAFinal() {
        Bracket b = Bracket.seed(players(2), 1);
        assertEquals(1, b.roundCount());
        assertEquals(1, b.ready().size());
        Series f = b.finalSeries();
        b.complete(f, Series.SIDE_B, "win");
        assertTrue(b.isFinished());
        assertEquals(f.b, b.champion());
    }

    @Test
    void winnersMoveUpToTheRightSide() {
        Bracket b = Bracket.seed(players(4), 7);
        Series s1 = b.rounds.get(0).get(0);
        Series s2 = b.rounds.get(0).get(1);
        b.complete(s1, Series.SIDE_A, "win");
        Series fin = b.finalSeries();
        assertEquals(s1.a, fin.a);
        assertNull(fin.b);
        assertEquals(Series.Status.WAITING, fin.status);
        b.complete(s2, Series.SIDE_B, "win");
        assertEquals(s2.b, fin.b);
        assertEquals(Series.Status.PENDING, fin.status);
    }

    @Test
    void doubleForfeitCascadesAsBye() {
        Bracket b = Bracket.seed(players(8), 3);
        Series s1 = b.rounds.get(0).get(0);
        Series s2 = b.rounds.get(0).get(1);
        UUID s1b = s1.b;
        b.forfeitBoth(s1);
        assertEquals(Series.NOBODY, s1.winner);
        assertNull(b.current(s1b));
        Series semi = b.next(s1);
        assertTrue(semi.byeA);
        // The semifinal waits for s2's winner, then that winner goes on without a fight.
        assertFalse(semi.isCompleted());
        b.forfeitBoth(s2);
        // BYE vs BYE in the semifinal: a BYE moves into the final.
        assertTrue(semi.isCompleted());
        assertEquals(Series.NOBODY, semi.winner);
        assertTrue(b.finalSeries().byeA);
        // The other half's winner becomes champion without a final fight.
        Series s3 = b.rounds.get(0).get(2);
        Series s4 = b.rounds.get(0).get(3);
        b.complete(s3, Series.SIDE_A, "win");
        b.complete(s4, Series.SIDE_A, "win");
        Series semi2 = b.next(s3);
        b.complete(semi2, Series.SIDE_B, "win");
        assertTrue(b.isFinished());
        assertEquals(s4.a, b.champion());
    }

    @Test
    void singleForfeitDecidesAtOnce() {
        Bracket b = Bracket.seed(players(4), 13);
        Series s1 = b.rounds.get(0).get(0);
        UUID other = s1.b;
        b.forfeit(s1.a);
        assertEquals(Series.SIDE_B, s1.winner);
        assertEquals(other, b.finalSeries().a);
    }

    @Test
    void forfeitBeforeOpponentKnownResolvesLater() {
        Bracket b = Bracket.seed(players(4), 11);
        Series s1 = b.rounds.get(0).get(0);
        Series s2 = b.rounds.get(0).get(1);
        b.complete(s1, Series.SIDE_A, "win");
        UUID finalist = s1.a;
        b.forfeit(finalist); // withdraws while the final waits for s2
        Series fin = b.finalSeries();
        assertTrue(fin.forfeitA);
        assertFalse(fin.isCompleted());
        b.complete(s2, Series.SIDE_A, "win");
        assertTrue(fin.isCompleted());
        assertEquals(s2.a, b.champion());
        assertEquals("forfeit", fin.reason);
    }

    @Test
    void reopenLockedOnceNextMatchStarted() {
        Bracket b = Bracket.seed(players(4), 5);
        Series s1 = b.rounds.get(0).get(0);
        Series s2 = b.rounds.get(0).get(1);
        b.complete(s1, Series.SIDE_A, "win");
        assertTrue(b.canReopen(s1));
        assertTrue(b.reopen(s1));
        assertNull(b.finalSeries().a);
        assertEquals(Series.Status.PENDING, s1.status);
        b.complete(s1, Series.SIDE_B, "win");
        b.complete(s2, Series.SIDE_A, "win");
        b.finalSeries().status = Series.Status.IN_PROGRESS;
        assertFalse(b.canReopen(s1));
        assertFalse(b.reopen(s1));
    }

    @Test
    void readyQueueLowestRoundFirst() {
        Bracket b = Bracket.seed(players(8), 9);
        b.complete(b.rounds.get(0).get(0), Series.SIDE_A, "win");
        b.complete(b.rounds.get(0).get(1), Series.SIDE_A, "win");
        List<Series> ready = b.ready();
        assertEquals(0, ready.get(0).round);
        assertEquals(1, ready.get(ready.size() - 1).round);
    }

    @Test
    void bitReversedOrderIsAPermutation() {
        int[] order = Bracket.bitReversedOrder(16);
        Set<Integer> seen = new HashSet<>();
        for (int i : order) seen.add(i);
        assertEquals(16, seen.size());
        assertEquals(0, order[0]);
        assertEquals(8, order[1]);
    }

    @Test
    void jsonRoundTrip() {
        Tournament t = new Tournament("t1");
        t.bracket = Bracket.seed(players(5), 1);
        t.entrants.add(new Tournament.Entrant(new UUID(0, 1), "Alice", 1));
        String json = TournamentStore.GSON.toJson(t);
        Tournament back = TournamentStore.GSON.fromJson(json, Tournament.class);
        assertEquals(t.bracket.size, back.bracket.size);
        assertEquals(t.bracket.rounds.get(0).get(0).a, back.bracket.rounds.get(0).get(0).a);
        assertEquals("Alice", back.nameOf(new UUID(0, 1)));
        assertEquals(json, TournamentStore.GSON.toJson(back));
    }

    @Test
    void fillEmptyWithByeVoidsFeedersAndAdvances() {
        Bracket b = Bracket.seed(players(8), 21);
        Series s1 = b.rounds.get(0).get(0);
        b.complete(s1, Series.SIDE_A, "win");
        Series semi = b.next(s1);
        Series s2 = b.rounds.get(0).get(1);
        s2.status = Series.Status.IN_PROGRESS;
        List<Series> started = b.fillEmpty(semi, Series.SIDE_B, null);
        assertEquals(List.of(s2), started);
        assertTrue(s2.isCompleted());
        assertEquals("voided", s2.reason);
        assertTrue(semi.isCompleted());
        assertEquals(s1.a, b.finalSeries().a);
        // Completing the voided feeder later must not touch the decided semifinal.
        assertNull(b.fillEmpty(semi, Series.SIDE_B, null));
    }

    @Test
    void fillEmptyWithPlayerMakesPairingPlayable() {
        Bracket b = Bracket.seed(players(4), 22);
        Series s1 = b.rounds.get(0).get(0);
        b.complete(s1, Series.SIDE_A, "win");
        UUID extra = new UUID(9, 9);
        b.fillEmpty(b.finalSeries(), Series.SIDE_B, extra);
        assertEquals(Series.Status.PENDING, b.finalSeries().status);
        assertEquals(extra, b.finalSeries().b);
        assertTrue(b.rounds.get(0).get(1).isCompleted());
    }
}
