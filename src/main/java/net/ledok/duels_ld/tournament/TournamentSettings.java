package net.ledok.duels_ld.tournament;

import java.util.ArrayList;
import java.util.List;

/**
 * The settings of one tournament (spec §1). The defaults live in {@code config/duels_ld/tournament.json}; each tournament
 * keeps its own copy, taken when it is created and editable until registration closes.
 *
 * <p>Plain public fields so Gson reads and writes it; {@link #normalize()} forces the combinations the spec fixes
 * ("No progression" turns the skill tree off and the HP mode to fixed) and {@link #validate(int)} lists what is wrong.
 */
public final class TournamentSettings {
    public enum LaunchMode { MANUAL, AUTO }
    public enum Progression { NONE, OWN }
    public enum HpMode { FIXED, OWN }
    public enum Disconnect { INSTANT, RECONNECT }
    /** How 3rd and 4th are decided between the semifinal losers (see {@link Placings}). */
    public enum ThirdPlace { ROUNDS_THEN_MATCH, ROUNDS, MATCH }

    /** The longest {@link #registrationMinutes}: one week. */
    public static final int MAX_REGISTRATION_MINUTES = 10080;

    /** 0 = unlimited (the bracket grows to the next power of two). */
    public int maxParticipants = 0;
    /**
     * 0 = none. A scheduled tournament starts only with at least this many registered players online (else it is
     * postponed 15 min once, then cancelled); a hand-run one can't be closed with fewer entrants.
     */
    public int minPlayers = 0;
    /**
     * Minutes registration stays open after staff open it; then the start works like a scheduled one (start, postpone
     * or cancel by {@link #minPlayers}). 0 = staff close it by hand. Scheduled tournaments keep their own start.
     */
    public int registrationMinutes = 0;
    /** 1, 3 or 5: first to {@code bestOf / 2 + 1} round wins. */
    public int bestOf = 3;
    /** Rounds record first, a 3rd-place match only on a tie (default); or rounds only; or always a match. */
    public ThirdPlace thirdPlace = ThirdPlace.ROUNDS_THEN_MATCH;
    public LaunchMode launchMode = LaunchMode.MANUAL;
    /** Auto-Mode: break for a freed arena before its next match. */
    public int breakSeconds = 60;
    /** Auto-Mode: how many arenas run matches at the same time. */
    public int activeArenas = 1;
    /** Arena names to use; empty = every arena that is ready for 1v1. */
    public List<String> arenas = new ArrayList<>();

    public Progression progression = Progression.NONE;
    /** Only with {@link Progression#OWN}: keep the skill tree's nodes. Always off with NONE. */
    public boolean includeSkillTree = true;
    /** Keep buffs and food effects from before the match; off = stripped before each round (and given back after). */
    public boolean keepBuffs = false;
    /** Fight in the player's own gear; off = tournament kits (Eden rental presets). */
    public boolean ownGear = false;
    /** The kit level folder (Kits_LD {@code falleneden:rental/<level>/…}) and, with "No progression", the level HP is set to. */
    public int level = 25;

    public boolean bans = true;
    public int bansPerPlayer = 1;
    public int banSeconds = 20;
    public int pickSeconds = 20;

    public HpMode hpMode = HpMode.FIXED;
    /** All damage between the two fighters is multiplied by this (1 = normal, 0.5 = half, 0.1 = a tenth). */
    public double damageMultiplier = 1.0;

    public int readySeconds = 60;
    public int countdownSeconds = 5;
    public int roundSeconds = 180;
    public int overtimeSeconds = 30;
    /** Healing during overtime is multiplied by this (0.5 = −50%). */
    public double overtimeHealing = 0.5;
    /** Double KOs in a row that are replayed; the next one is decided by damage dealt. */
    public int maxReplays = 2;

    public Disconnect disconnect = Disconnect.INSTANT;
    public int reconnectSeconds = 30;

    /** Optional champion reward: a console command ({@code {player}} = the champion's name); empty = none. */
    public String rewardCommand = "";
    /** Reward commands for places 2, 3 and 4 ({@code {player}} = their name); empty = none. Shared 3rd: both get 3rd's. */
    public String rewardCommand2 = "";
    public String rewardCommand3 = "";
    public String rewardCommand4 = "";

    public int winsNeeded() {
        return bestOf / 2 + 1;
    }

    /** Applies the spec's forced combinations. Returns this. */
    public TournamentSettings normalize() {
        if (progression == Progression.NONE) {
            includeSkillTree = false;
            hpMode = HpMode.FIXED;
        }
        if (ownGear) {
            bans = false;
        }
        if (arenas == null) {
            arenas = new ArrayList<>();
        }
        if (rewardCommand == null) {
            rewardCommand = "";
        }
        if (rewardCommand2 == null) rewardCommand2 = "";
        if (rewardCommand3 == null) rewardCommand3 = "";
        if (rewardCommand4 == null) rewardCommand4 = "";
        if (thirdPlace == null) thirdPlace = ThirdPlace.ROUNDS_THEN_MATCH;
        return this;
    }

    /**
     * What is wrong with these settings, as short codes (lang {@code duels_ld.tournament.invalid.<code>}).
     *
     * @param kitCount the number of tournament kits at {@link #level}, or -1 when unknown (the ban rule is skipped)
     */
    public List<String> validate(int kitCount) {
        List<String> problems = new ArrayList<>();
        if (maxParticipants != 0 && maxParticipants < 2) problems.add("max_participants");
        if (registrationMinutes < 0 || registrationMinutes > MAX_REGISTRATION_MINUTES) problems.add("registration_minutes");
        if (minPlayers < 0 || minPlayers == 1 || (maxParticipants != 0 && minPlayers > maxParticipants)) problems.add("min_players");
        if (!(damageMultiplier >= 0.01 && damageMultiplier <= 10)) problems.add("damage_multiplier");
        if (bestOf != 1 && bestOf != 3 && bestOf != 5) problems.add("best_of");
        if (breakSeconds < 0 || breakSeconds > 3600) problems.add("break_seconds");
        if (activeArenas < 1 || activeArenas > 64) problems.add("active_arenas");
        if (level < 1) problems.add("level");
        if (bansPerPlayer < 0 || banSeconds < 5 || pickSeconds < 5) problems.add("ban_timers");
        if (bans && !ownGear && kitCount >= 0 && bansPerPlayer * 2 > kitCount - 1) problems.add("too_many_bans");
        if (readySeconds < 10 || countdownSeconds < 0 || roundSeconds < 30) problems.add("timers");
        if (overtimeSeconds < 0 || overtimeHealing < 0 || overtimeHealing > 1) problems.add("overtime");
        if (maxReplays < 0) problems.add("max_replays");
        if (reconnectSeconds < 5) problems.add("reconnect_seconds");
        if (progression == Progression.NONE && hpMode != HpMode.FIXED) problems.add("hp_mode");
        return problems;
    }

    public TournamentSettings copy() {
        TournamentSettings c = new TournamentSettings();
        c.maxParticipants = maxParticipants;
        c.bestOf = bestOf;
        c.launchMode = launchMode;
        c.breakSeconds = breakSeconds;
        c.activeArenas = activeArenas;
        c.arenas = new ArrayList<>(arenas == null ? List.of() : arenas);
        c.progression = progression;
        c.includeSkillTree = includeSkillTree;
        c.keepBuffs = keepBuffs;
        c.ownGear = ownGear;
        c.thirdPlace = thirdPlace;
        c.rewardCommand2 = rewardCommand2;
        c.rewardCommand3 = rewardCommand3;
        c.rewardCommand4 = rewardCommand4;
        c.minPlayers = minPlayers;
        c.registrationMinutes = registrationMinutes;
        c.damageMultiplier = damageMultiplier;
        c.level = level;
        c.bans = bans;
        c.bansPerPlayer = bansPerPlayer;
        c.banSeconds = banSeconds;
        c.pickSeconds = pickSeconds;
        c.hpMode = hpMode;
        c.readySeconds = readySeconds;
        c.countdownSeconds = countdownSeconds;
        c.roundSeconds = roundSeconds;
        c.overtimeSeconds = overtimeSeconds;
        c.overtimeHealing = overtimeHealing;
        c.maxReplays = maxReplays;
        c.disconnect = disconnect;
        c.reconnectSeconds = reconnectSeconds;
        c.rewardCommand = rewardCommand;
        return c;
    }
}
