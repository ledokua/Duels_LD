package net.ledok.duels_ld.tournament.net;

import net.ledok.duels_ld.DuelsLdMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** Client → server: the bracket screen opened ({@code true}: send updates) or closed ({@code false}: stop). */
public record BracketViewPayload(boolean subscribe) implements CustomPacketPayload {
    public static final Type<BracketViewPayload> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(DuelsLdMod.MOD_ID, "bracket_view"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BracketViewPayload> CODEC = StreamCodec.of(
        (buf, p) -> buf.writeBoolean(p.subscribe),
        buf -> new BracketViewPayload(buf.readBoolean()));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
