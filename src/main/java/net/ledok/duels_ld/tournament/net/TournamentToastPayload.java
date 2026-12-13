package net.ledok.duels_ld.tournament.net;

import net.ledok.duels_ld.DuelsLdMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** Server → client: a tournament notice in the corner of the screen (a toast with a bell), e.g. registration opened. */
public record TournamentToastPayload(Component title, Component text) implements CustomPacketPayload {
    public static final Type<TournamentToastPayload> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(DuelsLdMod.MOD_ID, "tournament_toast"));

    public static final StreamCodec<RegistryFriendlyByteBuf, TournamentToastPayload> CODEC = StreamCodec.composite(
        ComponentSerialization.STREAM_CODEC, TournamentToastPayload::title,
        ComponentSerialization.STREAM_CODEC, TournamentToastPayload::text,
        TournamentToastPayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
