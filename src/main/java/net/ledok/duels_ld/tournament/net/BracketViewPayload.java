package net.ledok.duels_ld.tournament.net;

import net.ledok.duels_ld.DuelsLdMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * Client → server: the bracket screen opened ({@code true}: send updates) or closed ({@code false}: stop).
 * {@code tournament}: which one to watch ("" = keep the current one, else the player's own or the newest). Added in
 * 1.13.0 as a trailing field: older clients that don't send it still work.
 */
public record BracketViewPayload(boolean subscribe, String tournament) implements CustomPacketPayload {
    public static final Type<BracketViewPayload> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(DuelsLdMod.MOD_ID, "bracket_view"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BracketViewPayload> CODEC = StreamCodec.of(
        (buf, p) -> {
            buf.writeBoolean(p.subscribe);
            buf.writeUtf(p.tournament, 32);
        },
        buf -> new BracketViewPayload(buf.readBoolean(), buf.isReadable() ? buf.readUtf(32) : ""));

    public BracketViewPayload(boolean subscribe) {
        this(subscribe, "");
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
