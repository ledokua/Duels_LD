package net.ledok.duels_ld.tournament.net;

import net.ledok.duels_ld.DuelsLdMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.List;

/**
 * Server → client: Start Match on {@code series} should not run now (spec §4's double warning).
 *
 * <p>The screen shows warning 1/2 (yellow: {@code reasons}, Cancel focused, Proceed Anyway), then warning 2/2 (red,
 * confirm buttons active after 2 s) with one button per entry of {@code options}:
 * {@code force} = Force Start Match, {@code bye} = Grant Auto-Advance to {@code presentName} (BYE),
 * {@code assign} = Assign Player Manually (asks for a name). Empty {@code options}: it can't be overridden; warning 2/2
 * only offers Cancel. The choice goes back as {@link BracketActionPayload} {@code start}.
 */
public record BracketWarningPayload(String series, List<Component> reasons, List<String> options, String presentName)
        implements CustomPacketPayload {
    public static final Type<BracketWarningPayload> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(DuelsLdMod.MOD_ID, "bracket_warning"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BracketWarningPayload> CODEC = StreamCodec.composite(
        ByteBufCodecs.stringUtf8(32), BracketWarningPayload::series,
        ComponentSerialization.STREAM_CODEC.apply(ByteBufCodecs.list()), BracketWarningPayload::reasons,
        ByteBufCodecs.stringUtf8(32).apply(ByteBufCodecs.list()), BracketWarningPayload::options,
        ByteBufCodecs.stringUtf8(64), BracketWarningPayload::presentName,
        BracketWarningPayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
