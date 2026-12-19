package net.ledok.duels_ld.mixin;

import net.ledok.duels_ld.tournament.TournamentSpectate;
import net.minecraft.network.protocol.game.ServerboundTeleportToEntityPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Tournament watchers can't use the spectator hotbar's "Teleport to Player" (1.17.3): a target inside the watched
 * arena becomes their camera, anyone else is refused. Injected after {@code PacketUtils.ensureRunningOnSameThread}
 * (server thread only), like Arenas_LD's downed-spectator mixin; each mod only acts for its own players.
 */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class SpectatorTeleportMixin {
    @Shadow
    public ServerPlayer player;

    @Inject(method = "handleTeleportToEntityPacket", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/server/level/ServerLevel;)V",
            shift = At.Shift.AFTER), cancellable = true)
    private void duels_ld$watcherTeleport(ServerboundTeleportToEntityPacket packet, CallbackInfo ci) {
        if (!player.isSpectator()) return;
        boolean watching = TournamentSpectate.isWatching(player.getUUID());
        if (!watching && !net.ledok.duels_ld.manager.DuelManager.isInDuel(player)) return;
        Entity target = null;
        for (ServerLevel level : player.server.getAllLevels()) {
            target = packet.getEntity(level);
            if (target != null) break;
        }
        if (watching ? TournamentSpectate.teleportRequest(player, target)
                : net.ledok.duels_ld.manager.DuelManager.spectatorTeleportRequest(player, target)) {
            ci.cancel();
        }
    }
}
