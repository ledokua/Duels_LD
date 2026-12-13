package net.ledok.duels_ld.tournament;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * One tournament: its settings, the players who signed up, the bracket once registration closed, and the audit trail
 * of staff actions. Saved as JSON by {@link TournamentStore} after every change.
 */
public final class Tournament {
    public enum State {
        /** Created; settings can be changed, nobody can join yet. */
        DRAFT,
        REGISTRATION,
        /** Bracket seeded, matches are played. */
        RUNNING,
        /** Auto-Mode paused (matches already running finish). */
        PAUSED,
        FINISHED,
        CANCELLED;

        public boolean isOver() {
            return this == FINISHED || this == CANCELLED;
        }
    }

    public static final class Entrant {
        public UUID id;
        public String name;
        public long joinedAt;

        public Entrant() {
        }

        public Entrant(UUID id, String name, long joinedAt) {
            this.id = id;
            this.name = name;
            this.joinedAt = joinedAt;
        }
    }

    /** One confirmed staff action (spec §4: timestamp, admin, match, reason, action). */
    public static final class AuditEntry {
        public long at;
        public UUID admin;
        public String adminName;
        public String series;
        public String reason;
        public String action;

        public AuditEntry() {
        }

        public AuditEntry(long at, UUID admin, String adminName, String series, String reason, String action) {
            this.at = at;
            this.admin = admin;
            this.adminName = adminName;
            this.series = series;
            this.reason = reason;
            this.action = action;
        }
    }

    /** A player staff blocked from (re)joining (1.15.0). */
    public static final class Ban {
        public UUID id;
        public String name = "";
        public long at;
        /** Staff name, or "console". */
        public String by = "";
        public String reason = "";

        public Ban() {
        }

        public Ban(UUID id, String name, long at, String by, String reason) {
            this.id = id;
            this.name = name;
            this.at = at;
            this.by = by;
            this.reason = reason;
        }
    }

    /** "You were removed" for a player who was offline when staff removed them; shown at their next login. */
    public static final class KickNotice {
        public UUID player;
        public String reason = "";

        public KickNotice() {
        }

        public KickNotice(UUID player, String reason) {
            this.player = player;
            this.reason = reason;
        }
    }

    public String id;
    public String name = "";
    public State state = State.DRAFT;
    public TournamentSettings settings = new TournamentSettings();
    public long createdAt;
    @Nullable public UUID createdBy;
    public String createdByName = "";
    public List<Entrant> entrants = new ArrayList<>();
    /** Players who left after registration closed (they lost their pairing). */
    public List<UUID> withdrawn = new ArrayList<>();
    public long seed;
    @Nullable public Bracket bracket;
    @Nullable public UUID champion;
    public long finishedAt;
    /** Places 2–4 at the finish (null = nobody). {@code thirdShared}: rounds-only tie, {@link #fourth} is also 3rd. */
    @Nullable public UUID second;
    @Nullable public UUID third;
    @Nullable public UUID fourth;
    public boolean thirdShared;
    /** How 3rd was decided: rounds, match, walkover, shared, or "". */
    public String thirdHow = "";
    /** Players who got their place reward (places 2–4; the champion uses {@link #rewardGiven}). */
    public List<UUID> rewarded = new ArrayList<>();
    public boolean rewardGiven;
    public List<AuditEntry> audit = new ArrayList<>();
    /** Scheduled tournaments: when registration closes and the bracket starts (epoch ms); 0 = closed by staff. */
    public long startsAt;
    /** The schedule entry that created it ("" = made by hand). */
    public String scheduleId = "";
    /** The schedule occurrence it was made for (epoch ms of the planned start; 0 = made by hand). */
    public long scheduledFor;
    /** Registered players who were offline when it was cancelled for too few players: told at their next login. */
    public List<UUID> notifyCancelled = new ArrayList<>();
    /** Already postponed once for too few players online. */
    public boolean postponed;
    /** Registration reminders already sent (minutes before {@link #startsAt}: 60, 15, 5), so a restart doesn't resend. */
    public List<Integer> remindersSent = new ArrayList<>();
    /** Placed players whose Eden mail reward was sent (1.14.0); the others with coins or items are still pending. */
    public List<UUID> mailed = new ArrayList<>();
    /** Players staff removed and blocked from joining again (1.15.0); see {@link KickRule}. */
    public List<Ban> banned = new ArrayList<>();
    /**
     * Arenas this tournament rents from the draw to the finish (1.16.0): normal duels, wagers and matchmaking skip
     * them, and the tournament plays only on them. Empty = it rents nothing (plays on any free arena).
     */
    public List<String> rentedArenas = new ArrayList<>();
    /** Removed players still to be told at their next login (1.15.0). */
    public List<KickNotice> kickNotices = new ArrayList<>();

    public Tournament() {
    }

    public Tournament(String id) {
        this.id = id;
    }

    @Nullable
    public Entrant entrant(UUID player) {
        for (Entrant e : entrants) {
            if (e.id.equals(player)) return e;
        }
        return null;
    }

    public boolean isEntered(UUID player) {
        return entrant(player) != null;
    }

    public String nameOf(@Nullable UUID player) {
        if (player == null) return "?";
        Entrant e = entrant(player);
        return e != null ? e.name : player.toString().substring(0, 8);
    }

    public String displayName() {
        return name == null || name.isBlank() ? id : name;
    }

    public List<UUID> entrantIds() {
        List<UUID> out = new ArrayList<>(entrants.size());
        for (Entrant e : entrants) out.add(e.id);
        return out;
    }
}
