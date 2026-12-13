package net.ledok.duels_ld.tournament;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Staff kick (1.15.0): what a kick does per state, the block list, pending notices, panel status. */
class KickRuleTest {
    private static UUID p(int i) {
        return new UUID(0, i);
    }

    private static Tournament tournament(Tournament.State state, int... players) {
        Tournament t = new Tournament("t1");
        t.state = state;
        for (int i : players) t.entrants.add(new Tournament.Entrant(p(i), "p" + i, 0));
        return t;
    }

    @Test
    void outcomeByState() {
        assertEquals(KickRule.Outcome.REMOVE, KickRule.decide(tournament(Tournament.State.DRAFT, 1), p(1), false));
        assertEquals(KickRule.Outcome.REMOVE, KickRule.decide(tournament(Tournament.State.REGISTRATION, 1), p(1), true));
        assertEquals(KickRule.Outcome.OVER, KickRule.decide(tournament(Tournament.State.FINISHED, 1), p(1), false));
        assertEquals(KickRule.Outcome.OVER, KickRule.decide(tournament(Tournament.State.CANCELLED, 1), p(1), true));
        assertEquals(KickRule.Outcome.NOT_ENTERED, KickRule.decide(tournament(Tournament.State.REGISTRATION, 1), p(2), false));

        Tournament running = tournament(Tournament.State.RUNNING, 1, 2, 3, 4);
        running.bracket = Bracket.seed(List.of(p(1), p(2), p(3), p(4)), 3);
        assertEquals(KickRule.Outcome.FORFEIT, KickRule.decide(running, p(1), false));
        running.state = Tournament.State.PAUSED;
        assertEquals(KickRule.Outcome.FORFEIT, KickRule.decide(running, p(1), false));
    }

    @Test
    void alreadyOutOnlyBlocks() {
        Tournament t = tournament(Tournament.State.RUNNING, 1, 2, 3, 4);
        t.withdrawn.add(p(2));
        t.bracket = Bracket.seed(List.of(p(1), p(2), p(3), p(4)), 3);
        assertEquals(KickRule.Outcome.ALREADY_OUT, KickRule.decide(t, p(2), false));
        assertEquals(KickRule.Outcome.BLOCK_ONLY, KickRule.decide(t, p(2), true));
        KickRule.block(t, p(2), "p2", 1, "staff", "");
        assertEquals(KickRule.Outcome.ALREADY_OUT, KickRule.decide(t, p(2), true)); // blocked already
    }

    @Test
    void blockListAddsOnceAndUnblocks() {
        Tournament t = tournament(Tournament.State.REGISTRATION, 1);
        assertFalse(KickRule.isBanned(t, p(1)));
        assertTrue(KickRule.block(t, p(1), "Alice", 5, "Mod", "spam"));
        assertFalse(KickRule.block(t, p(1), "Alice", 6, "Mod", "again"));
        assertEquals(1, t.banned.size());
        assertEquals("spam", KickRule.ban(t, p(1)).reason);
        assertSame(t.banned.get(0), KickRule.bannedByName(t, "alice"));
        assertTrue(KickRule.unblock(t, p(1)));
        assertFalse(KickRule.unblock(t, p(1)));
        assertFalse(KickRule.isBanned(t, p(1)));
    }

    @Test
    void oldSavesHaveEmptyLists() {
        Tournament t = TournamentStore.GSON.fromJson("{\"id\":\"t1\",\"state\":\"REGISTRATION\"}", Tournament.class);
        assertNotNull(t.banned);
        assertNotNull(t.kickNotices);
        assertTrue(t.banned.isEmpty());
        assertFalse(KickRule.isBanned(t, p(1)));
        // And a block survives a save and load.
        KickRule.block(t, p(1), "Alice", 5, "Mod", "spam");
        KickRule.queueNotice(t, p(1), "spam");
        Tournament back = TournamentStore.GSON.fromJson(TournamentStore.GSON.toJson(t), Tournament.class);
        assertTrue(KickRule.isBanned(back, p(1)));
        assertEquals("Alice", back.banned.get(0).name);
        assertEquals("spam", KickRule.takeNotice(back, p(1)).reason);
    }

    @Test
    void noticeIsKeptOncePerPlayer() {
        Tournament t = tournament(Tournament.State.REGISTRATION);
        KickRule.queueNotice(t, p(1), "first");
        KickRule.queueNotice(t, p(1), "second");
        assertEquals(1, t.kickNotices.size());
        assertEquals("second", KickRule.takeNotice(t, p(1)).reason);
        assertNull(KickRule.takeNotice(t, p(1)));
    }

    @Test
    void statusForPanel() {
        Tournament reg = tournament(Tournament.State.REGISTRATION, 1, 2);
        assertEquals("", KickRule.status(reg, p(1)));
        KickRule.block(reg, p(2), "p2", 1, "Mod", "");
        assertEquals("blocked", KickRule.status(reg, p(2)));

        Tournament t = tournament(Tournament.State.RUNNING, 1, 2, 3, 4);
        t.bracket = Bracket.seed(List.of(p(1), p(2), p(3), p(4)), 3);
        Series semi = t.bracket.semifinals().get(0);
        UUID a = semi.a, b = semi.b;
        assertEquals("", KickRule.status(t, a));
        semi.status = Series.Status.IN_PROGRESS;
        assertEquals("in_match", KickRule.status(t, a));
        semi.status = Series.Status.PENDING;
        t.bracket.forfeit(b);
        assertEquals("out", KickRule.status(t, b));
        t.withdrawn.add(b);
        assertEquals("withdrawn", KickRule.status(t, b));
    }

    @Test
    void entrantByNameIgnoresCase() {
        Tournament t = tournament(Tournament.State.REGISTRATION, 1);
        assertSame(t.entrants.get(0), KickRule.entrantByName(t, "P1"));
        assertNull(KickRule.entrantByName(t, "p9"));
    }
}
