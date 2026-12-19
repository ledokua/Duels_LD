package net.ledok.duels_ld.tournament;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Audit H-1: which settings need the reward rights (1.17.5). */
class RewardRightsTest {
    @Test
    void rewardCommandKeys() {
        for (String k : new String[]{"rewardCommand", "rewardCommand2", "REWARDCOMMAND3", "rewardcommand4"}) {
            assertTrue(StaffRights.isRewardCommandKey(k), k);
            assertFalse(StaffRights.isRewardKey(k), k);
        }
    }

    @Test
    void coinAndItemKeys() {
        for (String k : new String[]{"rewardCoins1", "rewardcoins4", "rewardItems1", "REWARDITEMS3"}) {
            assertTrue(StaffRights.isRewardKey(k), k);
            assertFalse(StaffRights.isRewardCommandKey(k), k);
        }
    }

    @Test
    void otherKeysNeedOnlyStaff() {
        for (String k : new String[]{"activeArenas", "level", "thirdPlace", "registrationMinutes"}) {
            assertFalse(StaffRights.isRewardKey(k), k);
            assertFalse(StaffRights.isRewardCommandKey(k), k);
            assertTrue(StaffRights.mayEditSetting(null, k), k);
        }
    }
}
