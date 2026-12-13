package net.ledok.duels_ld.tournament.net;

import net.ledok.duels_ld.DuelsLdMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * Client → server (staff, checked on the server): an action from the tournament admin panel.
 *
 * <ul>
 *   <li>{@code subscribe} / {@code unsubscribe}: the panel is showing / gone (live updates).</li>
 *   <li>{@code create} ({@code value} = name), {@code open}, {@code close}, {@code cancel}, {@code pause},
 *       {@code resume}.</li>
 *   <li>{@code set} ({@code key}, {@code value}): one setting, as {@code /duel tournament set}.</li>
 *   <li>{@code save_defaults}: the open tournament's settings become the defaults for new ones.</li>
 *   <li>{@code bracket}: open the bracket screen.</li>
 * </ul>
 * The server answers with a chat line (result) and a fresh {@link AdminSyncPayload}.
 */
public record AdminActionPayload(String action, String key, String value) implements CustomPacketPayload {
    public static final Type<AdminActionPayload> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(DuelsLdMod.MOD_ID, "tournament_admin_action"));

    public static final StreamCodec<RegistryFriendlyByteBuf, AdminActionPayload> CODEC = StreamCodec.of(
        (buf, p) -> {
            buf.writeUtf(p.action, 32);
            buf.writeUtf(p.key, 64);
            buf.writeUtf(p.value, 1024);
        },
        buf -> new AdminActionPayload(buf.readUtf(32), buf.readUtf(64), buf.readUtf(1024)));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
