package net.ledok.duels_ld.integration;

import net.fabricmc.loader.api.FabricLoader;
import net.ledok.arenas_ld.api.ArenasCombatLog;
import net.ledok.duels_ld.DuelsLdMod;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Thin, optional bridge to Arenas_LD's combat log (LeDok 2026-11-18, option D). Arenas records a duel the same way
 * it records a dungeon run: hits (raw → applied, blocked by what), spell casts, effects, gear swaps, deaths, totals,
 * and stores one record that opens in its run details screen (Damage / Healing / Timeline). Duels only starts,
 * ends and opens those sessions; the recorder and the screen stay in Arenas.
 *
 * <p>Arenas_LD is a soft dependency, like {@link EdenBridge}: every method checks {@link #isAvailable()} first, and
 * Arenas classes are only touched inside {@link Impl}. The bridge turns on only when the installed Arenas has the
 * combat-session API ({@link #API_CLASS}, 4.42.0+), so an older Arenas is the same as none. Server thread only.
 */
public final class ArenasBridge {
    /** The Arenas class that carries the combat-session API (Arenas_LD 4.42.0+). */
    private static final String API_CLASS = "net.ledok.arenas_ld.api.ArenasCombatLog";

    private static final boolean AVAILABLE = FabricLoader.getInstance().isModLoaded("arenas_ld") && classExists(API_CLASS);

    private ArenasBridge() {
    }

    /** True when Arenas is installed and new enough to record duels. */
    public static boolean isAvailable() {
        return AVAILABLE;
    }

    /**
     * One fighter of a recorded match.
     *
     * @param side    the team label, "A" (team 1) or "B" (team 2)
     * @param loadout the rental kit id, or "" for the player's own gear
     */
    public record Fighter(UUID id, String side, String loadout) {
    }

    /** One fighter's totals for the whole match, as Arenas counted them. */
    public record Summary(float dealt, float taken, float healed, float blocked, float topHit, int kills, int deaths,
                          int assists, float bestMinute) {
    }

    /**
     * What ending a session gave back.
     *
     * @param recordId  the stored record ("" when nothing was stored)
     * @param summaries per fighter; empty when nothing was stored
     */
    public record Ended(String recordId, Map<UUID, Summary> summaries) {
        public static final Ended NONE = new Ended("", Map.of());
    }

    /** Whether the player is in a dungeon or raid run (Arenas won't record them in a second session). */
    public static boolean inRun(ServerPlayer player) {
        return AVAILABLE && player != null && Impl.inRun(player);
    }

    /**
     * Starts recording a match. Recording runs until {@link #end} or {@link #cancel}.
     *
     * @param key   the session key, {@code "duels:<match id>"}
     * @param title shown on the details screen and in the run browser
     * @return the session handle, or null when Arenas is missing or refused (someone is in a run)
     */
    public static @Nullable Object start(MinecraftServer server, String key, Component title, List<Fighter> fighters) {
        return AVAILABLE ? Impl.start(server, key, title, fighters) : null;
    }

    /** A fighter is back within the reconnect grace: keep recording them. */
    public static void rejoin(@Nullable Object handle, ServerPlayer player) {
        if (AVAILABLE && handle != null && player != null) {
            Impl.rejoin(handle, player);
        }
    }

    /** A fighter is out for good (forfeited by staying offline): their row shows "out". */
    public static void remove(@Nullable Object handle, UUID player) {
        if (AVAILABLE && handle != null) {
            Impl.remove(handle, player);
        }
    }

    /**
     * Stops recording and stores the record.
     *
     * @param result the winning side ("A" / "B") or "draw"
     */
    public static Ended end(MinecraftServer server, @Nullable Object handle, String result) {
        return AVAILABLE && handle != null ? Impl.end(server, handle, result) : Ended.NONE;
    }

    /** Stops recording without storing anything (the match was cancelled or the server is stopping). */
    public static void cancel(MinecraftServer server, @Nullable Object handle) {
        if (AVAILABLE && handle != null) {
            Impl.cancel(server, handle);
        }
    }

    /**
     * Opens a stored duel record on the viewer's screen. Arenas checks the viewer: fighters see their own matches,
     * {@code staff} sees every match.
     *
     * @return false when Arenas is missing or the record isn't there (or isn't the viewer's)
     */
    public static boolean openDetails(ServerPlayer viewer, String recordId, boolean staff) {
        return AVAILABLE && viewer != null && !recordId.isEmpty() && Impl.openDetails(viewer, recordId, staff);
    }

    private static boolean classExists(String name) {
        try {
            Class.forName(name, false, ArenasBridge.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    /** The only place that touches Arenas classes; loaded only when {@link #AVAILABLE}. */
    private static final class Impl {
        static boolean inRun(ServerPlayer player) {
            return ArenasCombatLog.inRun(player.getUUID());
        }

        static @Nullable Object start(MinecraftServer server, String key, Component title, List<Fighter> fighters) {
            List<ArenasCombatLog.Fighter> list = new ArrayList<>(fighters.size());
            for (Fighter f : fighters) {
                list.add(new ArenasCombatLog.Fighter(f.id(), f.side(), f.loadout() == null ? "" : f.loadout()));
            }
            ArenasCombatLog.Start start = ArenasCombatLog.start(server, key, title, list);
            if (start.session() == null) {
                DuelsLdMod.LOGGER.info("[Duels] Combat log not recorded for {}: {}", key,
                    start.refusal() == null ? "refused" : start.refusal().getString());
            }
            return start.session();
        }

        static void rejoin(Object handle, ServerPlayer player) {
            if (handle instanceof ArenasCombatLog.Session session && !session.ended()) {
                session.rejoin(player);
            }
        }

        static void remove(Object handle, UUID player) {
            if (handle instanceof ArenasCombatLog.Session session && !session.ended()) {
                session.remove(player);
            }
        }

        static Ended end(MinecraftServer server, Object handle, String result) {
            if (!(handle instanceof ArenasCombatLog.Session session) || session.ended()) {
                return Ended.NONE;
            }
            ArenasCombatLog.Result ended = session.end(server, result);
            if (ended == null) {
                return Ended.NONE;
            }
            Map<UUID, Summary> summaries = new HashMap<>();
            for (ArenasCombatLog.Summary s : ended.players()) {
                summaries.put(s.uuid(), new Summary(s.dealt(), s.taken(), s.healed(), s.blocked(), s.topHit(),
                    s.kills(), s.deaths(), s.assists(), s.bestMinute()));
            }
            return new Ended(ended.recordId() == null ? "" : ended.recordId(), summaries);
        }

        static void cancel(MinecraftServer server, Object handle) {
            if (handle instanceof ArenasCombatLog.Session session && !session.ended()) {
                session.cancel(server);
            }
        }

        static boolean openDetails(ServerPlayer viewer, String recordId, boolean staff) {
            return ArenasCombatLog.openDetails(viewer, recordId, staff);
        }
    }
}
