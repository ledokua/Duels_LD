package net.ledok.duels_ld.tournament;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** 1.17.0: carry-over bans (at least 3 kits left) and the spectator box. */
class BansAndSpectateTest {
    private static final List<String> KITS = List.of("a", "b", "c", "d", "e", "f", "g", "h");

    @Test
    void banCountKeepsThreeKits() {
        // floor((allowed - 3) / 2), capped by bansPerPlayer.
        assertEquals(2, BanRule.bansThisRound(2, 8, true));
        assertEquals(1, BanRule.bansThisRound(2, 6, true));
        assertEquals(1, BanRule.bansThisRound(2, 5, true));
        assertEquals(0, BanRule.bansThisRound(2, 4, true));
        assertEquals(0, BanRule.bansThisRound(2, 3, true));
        assertEquals(0, BanRule.bansThisRound(2, 1, true));
        assertEquals(0, BanRule.bansThisRound(0, 8, true));
        // Per round: always the setting.
        assertEquals(2, BanRule.bansThisRound(2, 4, false));
        assertEquals(0, BanRule.bansThisRound(-1, 4, false));
    }

    @Test
    void carryOverKeepsBansAcrossRounds() {
        Set<String> locked = new LinkedHashSet<>();
        // Round 1: 8 kits, 2 bans each.
        assertEquals(List.of("a", "b", "c", "d"), BanRule.apply(locked, List.of(List.of("a", "b"), List.of("c", "d")), KITS));
        Set<String> round2 = BanRule.atRoundStart(locked, true);
        assertEquals(Set.of("a", "b", "c", "d"), round2);
        List<String> allowed = BanRule.allowed(KITS, round2);
        assertEquals(List.of("e", "f", "g", "h"), allowed);
        // 4 left: no bans this round (3 must stay).
        assertEquals(0, BanRule.bansThisRound(2, allowed.size(), true));
        // Per round: the next round starts with nothing banned.
        assertTrue(BanRule.atRoundStart(locked, false).isEmpty());
    }

    @Test
    void sameBanTwiceCountsOnceAndNothingLeftIsRefused() {
        Set<String> locked = new LinkedHashSet<>(List.of("a"));
        assertEquals(List.of("b"), BanRule.apply(locked, List.of(List.of("b"), List.of("b", "a")), KITS));
        assertEquals(Set.of("a", "b"), locked);
        Set<String> all = new LinkedHashSet<>(List.of("x", "y"));
        Set<String> none = new LinkedHashSet<>();
        assertEquals(List.of(), BanRule.apply(none, List.of(List.of("x"), List.of("y")), all));
        assertTrue(none.isEmpty()); // every kit banned: this round's bans are dropped
    }

    @Test
    void boundsLeashAndClamp() {
        SpectateBounds b = SpectateBounds.of(10, 60, 10, 0, 70, 20); // x 0..11, y 60..71, z 10..21
        assertTrue(b.contains(5, 65, 15, 0));
        assertTrue(b.contains(-1.5, 65, 15, SpectateBounds.LEASH_MARGIN));
        assertFalse(b.contains(-2.5, 65, 15, SpectateBounds.LEASH_MARGIN));
        assertFalse(b.contains(5, 74, 15, SpectateBounds.LEASH_MARGIN));
        double[] c = b.clamp(-30, 100, 15, 0.5);
        assertEquals(0.5, c[0], 1e-9);
        assertEquals(70.5, c[1], 1e-9);
        assertEquals(15, c[2], 1e-9);
        double[] view = b.viewPoint(61);
        assertEquals(5.5, view[0], 1e-9);
        assertEquals(67, view[1], 1e-9);
        assertEquals(15.5, view[2], 1e-9);
        assertEquals(65.5, b.viewPoint(Double.NaN)[1], 1e-9);
        // Spawn high up: kept 1 block under the top.
        assertEquals(70, b.viewPoint(80)[1], 1e-9);
    }

    @Test
    void thinBoxClampsToTheMiddle() {
        SpectateBounds b = SpectateBounds.of(0, 0, 0, 0, 0, 0); // 1×1×1
        double[] c = b.clamp(5, 5, 5, 1.0);
        assertEquals(0.5, c[0], 1e-9);
        assertEquals(0.5, c[1], 1e-9);
        assertEquals(0.5, c[2], 1e-9);
    }
}
