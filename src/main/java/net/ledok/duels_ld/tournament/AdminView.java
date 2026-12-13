package net.ledok.duels_ld.tournament;

import com.google.gson.Gson;

import java.util.ArrayList;
import java.util.List;

/**
 * What the tournament admin panel shows (Moderation section, or {@code /duel tournament admin}), built on the server
 * and sent as JSON ({@link net.ledok.duels_ld.tournament.net.AdminSyncPayload}). Plain fields; read with {@link #fromJson}.
 */
public final class AdminView {
    private static final Gson GSON = new Gson();

    /** False: no open tournament (only Create and the history are shown). */
    public boolean active;
    /** Every open tournament, oldest first, for the panel's picker. */
    public List<Choice> tournaments = new ArrayList<>();
    /** The selected tournament (this staff member's choice, kept on the server); "" = none. Same as {@link #id}. */
    public String selected = "";
    public String id = "";
    public String name = "";
    /** {@link Tournament.State} name. */
    public String state = "";
    /** Names of the signed-up players who haven't withdrawn. */
    public List<String> entrants = new ArrayList<>();
    /** Every signed-up player of the selected tournament, in sign-up order (1.15.0, the Players tab). */
    public List<Player> players = new ArrayList<>();
    /** Players blocked from joining again (1.15.0). */
    public List<Player> blocked = new ArrayList<>();
    /** Of {@link #entrants}: online now. */
    public int online;
    /** Players can be removed now (DRAFT, REGISTRATION, RUNNING, PAUSED). */
    public boolean canKick;
    /** Every setting, in order, with its type, value and whether it can be changed now. */
    public List<Field> fields = new ArrayList<>();
    /** Reward items per place (index 0 = place 1), each an item stack as JSON ({@link RewardItems}). */
    public List<List<String>> rewardItems = new ArrayList<>();
    /** Items can be added or removed now (open tournament, not over). */
    public boolean rewardItemsEditable;
    /** Eden mail can deliver rewards now (else they stay pending until it can). */
    public boolean mailAvailable;
    /** Tournament kits at the tournament's level, -1 when Eden's rental isn't there. */
    public int kitCount = -1;
    /** Lang keys ({@code duels_ld.tournament.invalid.*}) of what is wrong with the settings now; empty = fine. */
    public List<String> problems = new ArrayList<>();
    /** The weekly schedule (Schedule tab): its time zone id and entries. */
    public String scheduleZone = "";
    public List<ScheduleEntry> schedule = new ArrayList<>();

    public static final class ScheduleEntry {
        public String id = "";
        public String name = "";
        public boolean enabled;
        /** MONDAY … SUNDAY. */
        public String day = "";
        /** HH:mm in {@link #scheduleZone}. */
        public String time = "";
        public int registrationHours;
        /** Next start and registration opening (epoch ms, server clock). */
        public long nextStart;
        public long opensAt;
        /** The tournament settings this entry's tournaments get (same shape as {@link AdminView#fields}). */
        public List<Field> fields = new ArrayList<>();
        /** Lang keys ({@code duels_ld.tournament.} + code) of what keeps it from running; empty = fine. */
        public List<String> problems = new ArrayList<>();
        /** Reward items per place, as {@link AdminView#rewardItems}. */
        public List<List<String>> rewardItems = new ArrayList<>();
    }

    public static final class Player {
        /** UUID as text (the panel's kick/unblock key). */
        public String id = "";
        public String name = "";
        public boolean online;
        /** {@link KickRule#status}: blocked, withdrawn, in_match, out, or "" (still in). */
        public String status = "";
        /** Blocked list only: who blocked them, why, when. */
        public String by = "";
        public String reason = "";
        public long at;
    }

    public static final class Choice {
        public String id = "";
        public String name = "";
        /** {@link Tournament.State} name. */
        public String state = "";
        /** Signed up and not withdrawn. */
        public int entrants;
    }

    /** Every arena (for the arena picker): name, and whether it is ready for 1v1 now. */
    public List<ArenaOption> arenaOptions = new ArrayList<>();

    public static final class ArenaOption {
        public String id = "";
        public boolean ready;
    }

    /** Newest first, at most 50. */
    public List<Audit> audit = new ArrayList<>();
    /** Finished and cancelled tournaments, newest first, at most 20. */
    public List<Past> history = new ArrayList<>();

    public static final class Field {
        public String key = "";
        /** int, double, bool, enum, list, string. */
        public String type = "";
        public String value = "";
        /** For enum: the allowed values (lower case). */
        public List<String> choices = new ArrayList<>();
        /** Can be changed now (state, and the combinations the spec fixes). */
        public boolean editable;
        /** Lang key explaining why not, when {@link #editable} is false; "" otherwise. */
        public String lockedReason = "";
    }

    public static final class Audit {
        public long at;
        public String admin = "";
        public String series = "";
        public String action = "";
        public String reason = "";
    }

    public static final class Past {
        public String id = "";
        public String name = "";
        public String state = "";
        public String champion = "";
        public long finishedAt;
        public int entrants;
    }

    public String toJson() {
        return GSON.toJson(this);
    }

    public static AdminView fromJson(String json) {
        AdminView v = GSON.fromJson(json, AdminView.class);
        return v == null ? new AdminView() : v;
    }
}
