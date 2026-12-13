package net.ledok.duels_ld.manager;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.world.BossEvent;
import net.minecraft.world.phys.Vec3;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * State shared by every active match (1v1 {@link ActiveDuel} and team {@link ActiveTeamDuel}):
 * the boss bar, countdown, timers, arena binding, and all per-player data (held in one
 * {@code Map<UUID, Participant>}). Subclasses only add their team layout and end-condition.
 */
public abstract class ActiveMatch {
    protected final Map<UUID, Participant> participants = new ConcurrentHashMap<>();

    private final DuelSettings settings;
    private final ServerBossEvent bossBar;
    private long startTime;
    private boolean countdown = true;
    private int initialCountdownSeconds;
    private int countdownSeconds;
    private int countdownTicks = 0;
    private String arenaName;
    private boolean matchmaking;
    /** The wager duel number this fight settles, or 0 for a ranked/plain duel. */
    private int wagerNumber;
    private long pausedMs = 0L;
    private long lastTickMs = 0L;
    /** Ranked rental pick phase (before the countdown): when it ends, 0 when there is none (any more). */
    private long pickEndsAt;
    /** The rental session id of this match ("duels:<id>"), null when nobody rents. */
    private String rentalSession;
    /** Short random id of this match; keys the rental session and the combat log ("duels:<id>"). */
    private final String matchId = UUID.randomUUID().toString().substring(0, 8);
    /** The Arenas combat-log session while the fight is recorded, else null ({@link DuelCombatLog}). */
    private Object combatLog;
    /** The stored combat record once the fight ended ("" = none), and each fighter's totals from it. */
    private String combatRecord = "";
    private Map<UUID, net.ledok.duels_ld.integration.ArenasBridge.Summary> combatSummaries = Map.of();
    /** The tournament series this match plays (all its rounds), or null. */
    private net.ledok.duels_ld.tournament.TournamentRound tournament;
    /** Reconnect grace for this match in ms, or -1 for the config's. */
    private long graceOverrideMs = -1L;

    protected ActiveMatch(DuelSettings settings) {
        this.settings = settings;
        this.initialCountdownSeconds = Math.max(1, MatchmakingConfigManager.getConfig().battle.countdownSeconds);
        this.countdownSeconds = this.initialCountdownSeconds;
        this.bossBar = new ServerBossEvent(
            Component.translatable("duels_ld.duel.boss_starting", countdownSeconds),
            BossEvent.BossBarColor.RED,
            BossEvent.BossBarOverlay.PROGRESS
        );
    }

    protected void addParticipant(UUID id, int team, float startHealth) {
        Participant p = new Participant();
        p.team = team;
        p.lastHealth = startHealth;
        participants.put(id, p);
    }

    protected Participant participant(UUID id) {
        return participants.computeIfAbsent(id, k -> new Participant());
    }

    // ── Match-wide state ───────────────────────────────────────────────────
    public DuelSettings getSettings() { return settings; }
    public ServerBossEvent getBossBar() { return bossBar; }

    public boolean isCountdown() { return countdown; }
    public void setCountdown(boolean countdown) { this.countdown = countdown; }
    public int getCountdownSeconds() { return countdownSeconds; }
    public int getInitialCountdownSeconds() { return initialCountdownSeconds; }
    public void decrementCountdown() { countdownSeconds--; }
    public int getCountdownTicks() { return countdownTicks; }
    public void incrementCountdownTicks() { countdownTicks++; }
    public void resetCountdownTicks() { countdownTicks = 0; }

    public long getStartTime() { return startTime; }
    public void setStartTime(long startTime) { this.startTime = startTime; }

    public String getArenaName() { return arenaName; }
    public void setArenaName(String arenaName) { this.arenaName = arenaName; }
    public boolean isMatchmaking() { return matchmaking; }
    public void setMatchmaking(boolean matchmaking) { this.matchmaking = matchmaking; }
    public int getWagerNumber() { return wagerNumber; }
    public void setWagerNumber(int wagerNumber) { this.wagerNumber = wagerNumber; }
    public boolean isWager() { return wagerNumber > 0; }

    public boolean isPickPhase() { return pickEndsAt > 0L; }
    public long getPickEndsAt() { return pickEndsAt; }
    public void setPickEndsAt(long pickEndsAt) { this.pickEndsAt = pickEndsAt; }
    public String getRentalSession() { return rentalSession; }
    public void setRentalSession(String rentalSession) { this.rentalSession = rentalSession; }

    public String getMatchId() { return matchId; }
    public net.ledok.duels_ld.tournament.TournamentRound getTournament() { return tournament; }
    public void setTournament(net.ledok.duels_ld.tournament.TournamentRound tournament) { this.tournament = tournament; }
    public boolean isTournament() { return tournament != null; }
    public long getGraceOverrideMs() { return graceOverrideMs; }
    public void setGraceOverrideMs(long graceOverrideMs) { this.graceOverrideMs = graceOverrideMs; }

    /** Starts the countdown again with {@code seconds} (a tournament's next round, or its own countdown length). */
    public void resetCountdown(int seconds) {
        this.initialCountdownSeconds = Math.max(1, seconds);
        this.countdownSeconds = this.initialCountdownSeconds;
        this.countdownTicks = 0;
        this.countdown = true;
    }
    public Object getCombatLog() { return combatLog; }
    public void setCombatLog(Object combatLog) { this.combatLog = combatLog; }
    public String getCombatRecord() { return combatRecord; }
    public Map<UUID, net.ledok.duels_ld.integration.ArenasBridge.Summary> getCombatSummaries() { return combatSummaries; }
    public void setCombatResult(String record, Map<UUID, net.ledok.duels_ld.integration.ArenasBridge.Summary> summaries) {
        this.combatRecord = record == null ? "" : record;
        this.combatSummaries = summaries == null ? Map.of() : Map.copyOf(summaries);
    }

    /** The player's team: 1 or 2 (0 when not in this match). */
    public int getTeamOf(UUID player) {
        Participant p = participants.get(player);
        return p == null ? 0 : p.team;
    }

    public long getPausedMs() { return pausedMs; }
    public void addPausedMs(long delta) { pausedMs += delta; }
    public void resetPausedMs() { pausedMs = 0L; }

    /** Returns ms since the previous tick (0 on the first call) and records the current time. */
    public long tickDelta(long now) {
        long delta = lastTickMs == 0L ? 0L : now - lastTickMs;
        lastTickMs = now;
        return delta;
    }

    /** Sum of every participant's accumulated points — a proxy for how much actually happened. */
    public double totalPoints() {
        double total = 0.0;
        for (Participant p : participants.values()) {
            total += p.points.getTotal();
        }
        return total;
    }

    // ── Per-player state ───────────────────────────────────────────────────
    public MatchPoints getPoints(UUID player) { return participant(player).points; }

    public float getLastHealth(UUID player) {
        Participant p = participants.get(player);
        return p == null ? 0.0f : p.lastHealth;
    }
    public void setLastHealth(UUID player, float health) { participant(player).lastHealth = health; }

    public void setSpawnPosition(UUID player, Vec3 pos) { participant(player).spawnPosition = pos; }
    public Vec3 getSpawnPosition(UUID player) {
        Participant p = participants.get(player);
        return p == null ? null : p.spawnPosition;
    }

    public void setSpawnFacing(UUID player, float yaw, float pitch) {
        Participant p = participant(player);
        p.spawnYaw = yaw;
        p.spawnPitch = pitch;
    }
    public float getSpawnYaw(UUID player) {
        Participant p = participants.get(player);
        return p == null ? 0.0f : p.spawnYaw;
    }
    public float getSpawnPitch(UUID player) {
        Participant p = participants.get(player);
        return p == null ? 0.0f : p.spawnPitch;
    }

    public void setFreezePosition(UUID player, Vec3 pos) { participant(player).freezePosition = pos; }
    public Vec3 getFreezePosition(UUID player) {
        Participant p = participants.get(player);
        return p == null ? null : p.freezePosition;
    }

    public void addDamage(UUID attacker, UUID target, float amount) {
        participant(attacker).damageDealt += amount;
        participant(target).damageTaken += amount;
    }
    public float getDamageDealt(UUID player) {
        Participant p = participants.get(player);
        return p == null ? 0f : p.damageDealt;
    }
    public float getDamageTaken(UUID player) {
        Participant p = participants.get(player);
        return p == null ? 0f : p.damageTaken;
    }

    /** The player's rental pick so far: kit id or null. */
    public String getRentalKit(UUID player) {
        Participant p = participants.get(player);
        return p == null ? null : p.rentalKit;
    }
    public java.util.List<String> getRentalSpells(UUID player) {
        Participant p = participants.get(player);
        return p == null ? java.util.List.of() : p.rentalSpells;
    }
    public void setRentalPick(UUID player, String kit, java.util.List<String> spells) {
        Participant p = participant(player);
        p.rentalKit = kit;
        p.rentalSpells = java.util.List.copyOf(spells);
    }
    /** The kit lent for the fight ("" = own gear). */
    public String getLentKit(UUID player) {
        Participant p = participants.get(player);
        return p == null ? "" : p.lentKit;
    }
    public void setLentKit(UUID player, String kit) { participant(player).lentKit = kit; }

    public void markDisconnected(UUID player, long now) {
        Participant p = participant(player);
        if (p.disconnectedAt == null) {
            p.disconnectedAt = now;
        }
    }
    public void clearDisconnected(UUID player) { participant(player).disconnectedAt = null; }
    public void setHealthAtDisconnect(UUID player, float health) { participant(player).healthAtDisconnect = health; }
    /** Health when the player last disconnected mid-match, NaN when unknown; reading clears it. */
    public float takeHealthAtDisconnect(UUID player) {
        Participant p = participants.get(player);
        if (p == null) {
            return Float.NaN;
        }
        float health = p.healthAtDisconnect;
        p.healthAtDisconnect = Float.NaN;
        return health;
    }
    public Long getDisconnectedAt(UUID player) {
        Participant p = participants.get(player);
        return p == null ? null : p.disconnectedAt;
    }
}
