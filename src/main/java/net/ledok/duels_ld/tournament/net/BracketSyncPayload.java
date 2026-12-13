package net.ledok.duels_ld.tournament.net;

import net.ledok.duels_ld.DuelsLdMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * Server → client: the bracket ({@link net.ledok.duels_ld.tournament.BracketView} as JSON). {@code open}: open the
 * screen; otherwise only update it if it is open. Sent to subscribers on every change and once a second while a
 * ready check or a break runs.
 */
public record BracketSyncPayload(boolean open, String json) implements CustomPacketPayload {
    public static final Type<BracketSyncPayload> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(DuelsLdMod.MOD_ID, "bracket_sync"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BracketSyncPayload> CODEC = StreamCodec.of(
        (buf, p) -> {
            buf.writeBoolean(p.open);
            buf.writeUtf(p.json, 1 << 20);
        },
        buf -> new BracketSyncPayload(buf.readBoolean(), buf.readUtf(1 << 20)));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
