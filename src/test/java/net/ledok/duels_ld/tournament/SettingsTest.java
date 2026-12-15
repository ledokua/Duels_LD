package net.ledok.duels_ld.tournament;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SettingsTest {
    @Test
    void defaultsAreValid() {
        assertEquals(List.of(), new TournamentSettings().normalize().validate(6));
        assertEquals(2, new TournamentSettings().winsNeeded());
        assertEquals(2, new TournamentSettings().activeArenas); // 1.17.4
    }

    @Test
    void defaultsAfterNormalizeShowTreeOff() {
        // Default progression is NONE, so the tree must read as off once normalized (shown by /duel tournament settings).
        TournamentSettings s = new TournamentSettings().normalize();
        assertFalse(s.includeSkillTree);
    }

    @Test
    void banRuleLeavesOneKit() {
        TournamentSettings s = new TournamentSettings();
        s.bansPerPlayer = 2;
        assertTrue(s.validate(5).isEmpty());          // 4 <= 4
        assertTrue(s.validate(4).contains("too_many_bans")); // 4 > 3
        assertTrue(s.validate(-1).isEmpty());          // unknown kit count: skipped
        s.ownGear = true;
        s.normalize();
        assertFalse(s.bans);
        assertTrue(s.validate(1).isEmpty());
    }

    @Test
    void noProgressionForcesTreeOffAndFixedHp() {
        TournamentSettings s = new TournamentSettings();
        s.progression = TournamentSettings.Progression.NONE;
        s.includeSkillTree = true;
        s.hpMode = TournamentSettings.HpMode.OWN;
        s.normalize();
        assertFalse(s.includeSkillTree);
        assertEquals(TournamentSettings.HpMode.FIXED, s.hpMode);
    }

    @Test
    void editorParsesTypes() {
        TournamentSettings s = new TournamentSettings();
        assertNull(SettingsEditor.set(s, "bestOf", "5"));
        assertEquals(5, s.bestOf);
        assertNull(SettingsEditor.set(s, "launchmode", "auto"));
        assertEquals(TournamentSettings.LaunchMode.AUTO, s.launchMode);
        assertNull(SettingsEditor.set(s, "keepBuffs", "on"));
        assertTrue(s.keepBuffs);
        assertNull(SettingsEditor.set(s, "arenas", "a1, a2"));
        assertEquals(List.of("a1", "a2"), s.arenas);
        assertNull(SettingsEditor.set(s, "arenas", "-"));
        assertEquals(List.of(), s.arenas);
        assertNull(SettingsEditor.set(s, "overtimeHealing", "0.25"));
        assertEquals(0.25, s.overtimeHealing);
        assertEquals("unknown_key", SettingsEditor.set(s, "nope", "1"));
        assertEquals("bad_value", SettingsEditor.set(s, "bestOf", "x"));
        assertEquals("bad_value", SettingsEditor.set(s, "disconnect", "maybe"));
        assertEquals(List.of("manual", "auto"), SettingsEditor.choices("launchMode"));
        assertTrue(SettingsEditor.values(s).containsKey("rewardCommand"));
        assertTrue(new TournamentSettings().copy().validate(6).isEmpty());
    }

    @Test
    void minPlayersAndDamageMultiplier() {
        TournamentSettings s = new TournamentSettings();
        s.minPlayers = 1;
        assertTrue(s.validate(6).contains("min_players"));
        s.minPlayers = 8;
        s.maxParticipants = 4;
        assertTrue(s.validate(6).contains("min_players"));
        s.maxParticipants = 0;
        assertFalse(s.validate(6).contains("min_players"));
        s.damageMultiplier = 0;
        assertTrue(s.validate(6).contains("damage_multiplier"));
        assertNull(SettingsEditor.set(s, "damageMultiplier", "0.1"));
        assertTrue(s.validate(6).isEmpty());
        TournamentSettings c = s.copy();
        assertEquals(8, c.minPlayers);
        assertEquals(0.1, c.damageMultiplier);
    }
}
