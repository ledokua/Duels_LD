package net.ledok.duels_ld.tournament.net;

import net.ledok.duels_ld.DuelsLdMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * Client → server: a staff action from the bracket screen (permission 2, checked on the server).
 *
 * <ul>
 *   <li>{@code check_start}: Start Match was clicked. The server starts at once when nothing is wrong, otherwise
 *       answers with a {@link BracketWarningPayload} (no start).</li>
 *   <li>{@code start} after both warnings, {@code arg}: {@code force}, {@code bye} (advance the present player) or
 *       {@code assign:<player name>}. Accepted only within 2 minutes of this staff member's {@code check_start} for
 *       the same series.</li>
 *   <li>{@code award} ({@code side} 1/2), {@code restart}, {@code dq} ({@code side} 1/2): after the screen's own
 *       confirmation.</li>
 *   <li>{@code pause}, {@code resume}: Auto-Mode ({@code series} unused).</li>
 * </ul>
 * {@code tournament}: the tournament shown (1.13.0, trailing field; "" from older clients = the one they watch).
 */
public record BracketActionPayload(String action, String series, int side, String arg, String tournament)
        implements CustomPacketPayload {
    public static final Type<BracketActionPayload> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(DuelsLdMod.MOD_ID, "bracket_action"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BracketActionPayload> CODEC = StreamCodec.of(
        (buf, p) -> {
            buf.writeUtf(p.action, 32);
            buf.writeUtf(p.series, 32);
            buf.writeVarInt(p.side);
            buf.writeUtf(p.arg, 256);
            buf.writeUtf(p.tournament, 32);
        },
        buf -> new BracketActionPayload(buf.readUtf(32), buf.readUtf(32), buf.readVarInt(), buf.readUtf(256),
            buf.isReadable() ? buf.readUtf(32) : ""));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
