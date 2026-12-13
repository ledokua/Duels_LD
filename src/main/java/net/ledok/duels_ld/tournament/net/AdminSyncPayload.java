package net.ledok.duels_ld.tournament.net;

import net.ledok.duels_ld.DuelsLdMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * Server → client (staff): the tournament admin panel ({@link net.ledok.duels_ld.tournament.AdminView} as JSON).
 * {@code open}: open Duels' own admin screen; otherwise update whatever panel is showing (own screen or the Moderation
 * section). Sent on subscribe and after every change.
 */
public record AdminSyncPayload(boolean open, String json) implements CustomPacketPayload {
    public static final Type<AdminSyncPayload> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(DuelsLdMod.MOD_ID, "tournament_admin_sync"));

    public static final StreamCodec<RegistryFriendlyByteBuf, AdminSyncPayload> CODEC = StreamCodec.of(
        (buf, p) -> {
            buf.writeBoolean(p.open);
            buf.writeUtf(p.json, 1 << 20);
        },
        buf -> new AdminSyncPayload(buf.readBoolean(), buf.readUtf(1 << 20)));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
