package net.ledok.duels_ld.tournament;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Mail rewards: who gets which place's rewards, and the mailed/pending bookkeeping. */
class RewardMailTest {
    private static final UUID A = new UUID(0, 1), B = new UUID(0, 2), C = new UUID(0, 3), D = new UUID(0, 4);

    private static Tournament finished(boolean sharedThird) {
        Tournament t = new Tournament("t1");
        t.state = Tournament.State.FINISHED;
        t.champion = A;
        t.second = B;
        t.third = C;
        t.fourth = D;
        t.thirdShared = sharedThird;
        return t;
    }

    @Test
    void sharedThirdGetsPlaceThreeForBoth() {
        Tournament t = finished(true);
        t.settings.rewardCoins3 = 100;
        t.settings.rewardCoins4 = 50;
        List<RewardMail.Due> due = RewardMail.pending(t);
        assertEquals(List.of(new RewardMail.Due(C, 3), new RewardMail.Due(D, 3)), due);
        assertEquals(3, RewardMail.placeOf(t, D));
    }

    @Test
    void fourthGetsPlaceFourWhenNotShared() {
        Tournament t = finished(false);
        t.settings.rewardCoins1 = 500;
        t.settings.rewardItems4.add("{\"id\":\"minecraft:diamond\",\"count\":1}");
        assertEquals(List.of(new RewardMail.Due(A, 1), new RewardMail.Due(D, 4)), RewardMail.pending(t));
    }

    @Test
    void mailedPlayersAreNoLongerPending() {
        Tournament t = finished(false);
        t.settings.rewardCoins1 = 1;
        t.settings.rewardCoins2 = 1;
        assertEquals(2, RewardMail.pending(t).size());
        assertTrue(RewardMail.markMailed(t, A));
        assertFalse(RewardMail.markMailed(t, A)); // never twice
        assertEquals(List.of(new RewardMail.Due(B, 2)), RewardMail.pending(t));
    }

    @Test
    void nothingBeforeTheFinishOrWithoutRewards() {
        Tournament t = finished(false);
        assertTrue(RewardMail.pending(t).isEmpty()); // no coins, no items
        t.settings.rewardCoins1 = 10;
        t.state = Tournament.State.RUNNING;
        assertTrue(RewardMail.pending(t).isEmpty());
        t.state = Tournament.State.CANCELLED;
        assertTrue(RewardMail.pending(t).isEmpty());
    }

    @Test
    void samePlayerTwiceIsPlacedOnce() {
        Tournament t = finished(false);
        t.fourth = null;
        t.third = A; // can't happen, but never mail twice
        assertEquals(List.of(new RewardMail.Due(A, 1), new RewardMail.Due(B, 2)), RewardMail.placed(t));
    }

    @Test
    void rewardSettings() {
        TournamentSettings s = new TournamentSettings();
        assertFalse(SettingsEditor.keys().contains("rewardItems1")); // items aren't text settings
        assertTrue(SettingsEditor.keys().contains("rewardCoins1"));
        s.rewardCoins2 = TournamentSettings.MAX_REWARD_COINS + 1;
        assertTrue(s.validate(6).contains("reward_coins"));
        s.rewardCoins2 = 0;
        for (int i = 0; i < 28; i++) s.rewardItems1.add("x");
        assertTrue(s.validate(6).contains("reward_items"));
        TournamentSettings c = s.copy();
        assertEquals(28, c.rewardItems(1).size());
        c.rewardItems(1).clear();
        assertEquals(28, s.rewardItems(1).size()); // deep copy
        s.rewardItems1 = null;
        assertTrue(s.normalize().rewardItems(1).isEmpty());
    }
}
