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
    public boolean rewardGiven;
    public List<AuditEntry> audit = new ArrayList<>();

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
