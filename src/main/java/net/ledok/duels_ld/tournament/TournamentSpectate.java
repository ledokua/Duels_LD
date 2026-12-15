package net.ledok.duels_ld.tournament;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.ledok.busylib.BusyState;
import net.ledok.duels_ld.DuelsLdMod;
import net.ledok.duels_ld.Later;
import net.ledok.duels_ld.api.DuelsApi;
import net.ledok.duels_ld.manager.ArenaManager;
import net.ledok.duels_ld.manager.DuelManager;
import net.minecraft.ChatFormatting;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.storage.LevelResource;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Watching a running tournament match (1.17.0, LeDok 2026-12-13): anyone who isn't busy goes into vanilla spectator
 * mode inside the arena, leashed to its bounds (+{@link SpectateBounds#LEASH_MARGIN} blocks), and can't look through
 * an entity outside them.
 *
 * <p>Where they stood (dimension, position, rotation, game mode) is saved to
 * {@code <world>/data/duels_ld/spectators/<uuid>.json} before anything changes, and given back on {@code unwatch},
 * when the match ends, at server stop, or a second after their next login (after a disconnect or a crash). The file
 * goes once they are back. While watching they are busy (BusyLib reason {@link #BUSY_REASON}): no queue, wager or
 * other activity; joining a tournament is refused; their own tournament match takes them out first.
 */
public final class TournamentSpectate {
    public static final String BUSY_REASON = "duels_ld:watching";
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    /** Ticks after login before the restore (never inside the JOIN event). */
    private static final int LOGIN_DELAY_TICKS = 20;

    /** Online players watching → what they watch. */
    private static final Map<UUID, Watch> WATCHING = new HashMap<>();
    @Nullable private static Path dir;

    private record Watch(String tournamentId, String seriesId, String arena) {
    }

    /** Saved as JSON: where the player goes back to. */
    static final class Spot {
        String dimension = "minecraft:overworld";
        double x;
        double y;
        double z;
        float yaw;
        float pitch;
        String gameMode = "survival";
    }

    private TournamentSpectate() {
    }

    private static MutableComponent tr(String key, Object... args) {
        return Component.translatable("duels_ld.tournament.watch." + key, args);
    }

    static void init() {
        ServerLifecycleEvents.SERVER_STARTING.register(server -> dir = server.getWorldPath(LevelResource.ROOT).normalize()
                .resolve("data").resolve(DuelsLdMod.MOD_ID).resolve("spectators"));
        // Before players are saved and removed: everyone watching goes back where they were.
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            for (UUID id : new ArrayList<>(WATCHING.keySet())) {
                ServerPlayer p = server.getPlayerList().getPlayer(id);
                if (p != null) restore(server, p, null);
            }
            WATCHING.clear();
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            WATCHING.clear();
            dir = null;
        });
        ServerTickEvents.END_SERVER_TICK.register(TournamentSpectate::tick);
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            // The file stays: they are restored at their next login.
            if (WATCHING.remove(handler.getPlayer().getUUID()) != null) {
                BusyState.clearBusy(handler.getPlayer().getUUID(), BUSY_REASON);
                BracketSync.markDirty();
            }
        });
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            UUID id = handler.getPlayer().getUUID();
            BusyState.clearBusy(id, BUSY_REASON); // a stale mark from before a crash
            if (dir == null || !Files.exists(file(id))) return;
            Later.run(server, LOGIN_DELAY_TICKS, () -> {
                ServerPlayer p = server.getPlayerList().getPlayer(id);
                if (p != null && !WATCHING.containsKey(id)) restore(server, p, tr("restored_login"));
            });
        });
    }

    // ---- queries ----

    public static boolean isWatching(UUID player) {
        return WATCHING.containsKey(player);
    }

    /** Spectators of one series now. */
    public static int count(String tournamentId, String seriesId) {
        int n = 0;
        for (Watch w : WATCHING.values()) {
            if (w.tournamentId.equals(tournamentId) && w.seriesId.equals(seriesId)) n++;
        }
        return n;
    }

    /** Busy for a reason other than watching (BusyLib). */
    public static boolean busyElsewhere(UUID player) {
        Set<String> reasons = new HashSet<>(BusyState.getReasons(player));
        reasons.remove(BUSY_REASON);
        return !reasons.isEmpty();
    }

    // ---- start and stop ----

    /** Starts (or moves) watching {@code seriesId} of {@code t}. */
    public static TournamentManager.Result watch(ServerPlayer player, @Nullable Tournament t, String seriesId) {
        MinecraftServer server = player.server;
        Series s = t == null || t.bracket == null ? null : t.bracket.find(seriesId);
        if (s == null) return fail(Component.translatable("duels_ld.tournament.error.no_series", seriesId));
        if (s.status != Series.Status.IN_PROGRESS && s.status != Series.Status.PICKING) return fail(tr("not_live", s.id));
        UUID id = player.getUUID();
        if (s.has(id)) return fail(tr("own"));
        Component busy = busyReason(player);
        if (busy != null) return fail(busy);
        ArenaManager.Arena arena = s.arena == null || s.arena.isEmpty() ? null : ArenaManager.getArena(s.arena);
        ServerLevel level = arena == null ? null : server.getLevel(arena.getDimensionKey());
        if (arena == null || !ArenaManager.hasBounds(arena) || level == null) return fail(tr("no_arena", s.id));
        boolean moving = WATCHING.containsKey(id);
        if (!moving && !save(player)) return fail(tr("save_failed"));
        WATCHING.put(id, new Watch(t.id, s.id, arena.name));
        BusyState.setBusy(id, BUSY_REASON);
        player.closeContainer();
        player.setGameMode(GameType.SPECTATOR);
        player.setCamera(player);
        double[] at = bounds(arena).viewPoint(spawnY(arena));
        player.teleportTo(level, at[0], at[1], at[2], player.getYRot(), 45f);
        player.sendSystemMessage(tr("started", TournamentManager.matchLabel(t, s), t.nameOf(s.a), t.nameOf(s.b))
                .withStyle(ChatFormatting.AQUA).append(" ").append(leaveButton()));
        BracketSync.markDirty();
        return TournamentManager.Result.ok(tr("hint"));
    }

    /** {@code /duel tournament unwatch}. */
    public static TournamentManager.Result unwatch(ServerPlayer player) {
        if (!WATCHING.containsKey(player.getUUID())) return fail(tr("not_watching"));
        restore(player.server, player, null);
        return TournamentManager.Result.ok(tr("left"));
    }

    /** Their own tournament match starts: back to their spot first (the duel saves that spot). */
    static void stopFor(MinecraftServer server, ServerPlayer player) {
        if (WATCHING.containsKey(player.getUUID())) restore(server, player, tr("left_for_match"));
    }

    /** Why the player can't start watching now, or null. */
    @Nullable
    private static Component busyReason(ServerPlayer player) {
        UUID id = player.getUUID();
        if (player.isDeadOrDying()) return tr("busy.dead");
        if (player.isPassenger() || player.isVehicle()) return tr("busy.riding");
        if (DuelManager.isInDuel(player)) return tr("busy.duel");
        DuelsApi.QueueState queue = DuelsApi.queueState(id);
        if (queue.queued() || queue.pending()) return tr("busy.queue");
        if (SeriesRunner.isInAnyCheck(id)) return tr("busy.ready_check");
        if (net.ledok.duels_ld.integration.ArenasBridge.inRun(player)) return tr("busy.activity");
        if (busyElsewhere(id)) return tr("busy.activity");
        return null;
    }

    private static Component leaveButton() {
        return tr("leave_button").withStyle(style -> style.withColor(ChatFormatting.RED)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/duel tournament unwatch"))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, tr("leave_hint"))));
    }

    /** The chat [Watch] button for a match that just started. */
    public static Component watchButton(Tournament t, Series s) {
        return tr("button").withStyle(style -> style.withColor(ChatFormatting.AQUA)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/duel tournament watch " + s.id + " " + t.id))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, tr("button_hint", s.id))));
    }

    /**
     * Back to the saved spot and game mode, even if that spot is unsafe now (no new spot is made up). Without a saved
     * spot only spectator mode ends (to survival). {@code message} null: the default line.
     */
    private static void restore(MinecraftServer server, ServerPlayer player, @Nullable Component message) {
        UUID id = player.getUUID();
        WATCHING.remove(id);
        BusyState.clearBusy(id, BUSY_REASON);
        player.setCamera(player);
        Spot spot = load(id);
        if (spot != null) {
            ResourceLocation dim = ResourceLocation.tryParse(spot.dimension);
            ServerLevel level = dim == null ? null : server.getLevel(ResourceKey.create(Registries.DIMENSION, dim));
            if (level == null) {
                DuelsLdMod.LOGGER.warn("[Duels] Spectator {}: dimension {} is gone; back to the overworld at the same spot.",
                        player.getGameProfile().getName(), spot.dimension);
                level = server.overworld();
            }
            player.teleportTo(level, spot.x, spot.y, spot.z, spot.yaw, spot.pitch);
            GameType mode = GameType.byName(spot.gameMode, GameType.SURVIVAL);
            player.setGameMode(mode);
        } else if (player.isSpectator()) {
            player.setGameMode(GameType.SURVIVAL);
        }
        delete(id);
        player.sendSystemMessage((message != null ? message.copy() : tr("restored")).withStyle(ChatFormatting.GRAY));
        BracketSync.markDirty();
    }

    // ---- tick: leash, camera, match over ----

    private static void tick(MinecraftServer server) {
        if (WATCHING.isEmpty()) return;
        boolean checkMatch = server.getTickCount() % 10 == 0;
        for (Map.Entry<UUID, Watch> e : new ArrayList<>(WATCHING.entrySet())) {
            ServerPlayer p = server.getPlayerList().getPlayer(e.getKey());
            if (p == null) continue;
            Watch w = e.getValue();
            if (checkMatch && !stillLive(w)) {
                restore(server, p, tr("ended"));
                continue;
            }
            ArenaManager.Arena arena = ArenaManager.getArena(w.arena);
            ServerLevel level = arena == null ? null : server.getLevel(arena.getDimensionKey());
            if (arena == null || level == null || !ArenaManager.hasBounds(arena)) {
                restore(server, p, tr("ended"));
                continue;
            }
            if (!p.isSpectator()) p.setGameMode(GameType.SPECTATOR); // someone changed it: watching means spectator
            SpectateBounds box = bounds(arena);
            Entity camera = p.getCamera();
            if (camera != p && (camera.level() != level || camera.isRemoved()
                    || !box.contains(camera.getX(), camera.getY(), camera.getZ(), SpectateBounds.LEASH_MARGIN))) {
                p.setCamera(p);
            }
            if (p.level() != level) {
                double[] at = box.viewPoint(spawnY(arena));
                p.teleportTo(level, at[0], at[1], at[2], p.getYRot(), p.getXRot());
            } else if (!box.contains(p.getX(), p.getY(), p.getZ(), SpectateBounds.LEASH_MARGIN)) {
                double[] at = box.clamp(p.getX(), p.getY(), p.getZ(), 0.5);
                p.teleportTo(level, at[0], at[1], at[2], p.getYRot(), p.getXRot());
            }
        }
    }

    /**
     * The spectator hotbar's "Teleport to Player" for a watcher (1.17.3, same rule as Arenas' downed spectators): never
     * a teleport. A target inside the watched arena becomes the camera; anyone else is refused with a message.
     * Returns false when {@code player} isn't watching (the packet then runs as vanilla).
     */
    public static boolean teleportRequest(ServerPlayer player, @Nullable Entity target) {
        Watch w = WATCHING.get(player.getUUID());
        if (w == null) return false;
        ArenaManager.Arena arena = ArenaManager.getArena(w.arena);
        ServerLevel level = arena == null ? null : player.server.getLevel(arena.getDimensionKey());
        if (target != null && target != player && level != null && target.level() == level && !target.isRemoved()
                && ArenaManager.hasBounds(arena)
                && bounds(arena).contains(target.getX(), target.getY(), target.getZ(), SpectateBounds.LEASH_MARGIN)) {
            player.setCamera(target);
        } else {
            player.sendSystemMessage(tr("teleport_refused").withStyle(ChatFormatting.RED));
        }
        return true;
    }

    private static boolean stillLive(Watch w) {
        Tournament t = TournamentManager.get(w.tournamentId);
        Series s = t == null || t.bracket == null || t.state.isOver() ? null : t.bracket.find(w.seriesId);
        return s != null && (s.status == Series.Status.IN_PROGRESS || s.status == Series.Status.PICKING)
                && w.arena.equals(s.arena);
    }

    private static SpectateBounds bounds(ArenaManager.Arena arena) {
        return SpectateBounds.of(arena.pos1.getX(), arena.pos1.getY(), arena.pos1.getZ(),
                arena.pos2.getX(), arena.pos2.getY(), arena.pos2.getZ());
    }

    /** Average spawn height of the arena, or NaN. */
    private static double spawnY(ArenaManager.Arena arena) {
        var spawns = ArenaManager.allSpawns(arena);
        if (spawns.isEmpty()) return Double.NaN;
        double sum = 0;
        for (ArenaManager.SpawnPoint sp : spawns) sum += sp.y;
        return sum / spawns.size();
    }

    // ---- store ----

    private static Path file(UUID id) {
        return dir.resolve(id + ".json");
    }

    private static boolean save(ServerPlayer player) {
        if (dir == null) return false;
        Spot spot = new Spot();
        spot.dimension = player.level().dimension().location().toString();
        spot.x = player.getX();
        spot.y = player.getY();
        spot.z = player.getZ();
        spot.yaw = player.getYRot();
        spot.pitch = player.getXRot();
        spot.gameMode = player.gameMode.getGameModeForPlayer().getName();
        try {
            Files.createDirectories(dir);
            Path tmp = dir.resolve(player.getUUID() + ".json.tmp");
            try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                GSON.toJson(spot, w);
            }
            Files.move(tmp, file(player.getUUID()), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (IOException e) {
            DuelsLdMod.LOGGER.error("[Duels] Couldn't save the spectator spot of {}", player.getGameProfile().getName(), e);
            return false;
        }
    }

    @Nullable
    private static Spot load(UUID id) {
        if (dir == null || !Files.exists(file(id))) return null;
        try (Reader r = Files.newBufferedReader(file(id), StandardCharsets.UTF_8)) {
            return GSON.fromJson(r, Spot.class);
        } catch (IOException | JsonParseException e) {
            DuelsLdMod.LOGGER.error("[Duels] Couldn't read the spectator spot {}", file(id), e);
            return null;
        }
    }

    private static void delete(UUID id) {
        if (dir == null) return;
        try {
            Files.deleteIfExists(file(id));
        } catch (IOException e) {
            DuelsLdMod.LOGGER.error("[Duels] Couldn't delete the spectator spot {}", file(id), e);
        }
    }

    private static TournamentManager.Result fail(Component message) {
        return new TournamentManager.Result(false, message);
    }
}
