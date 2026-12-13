package net.ledok.duels_ld.tournament;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/**
 * Short durations for chat: "2 h 15 min", "45 min", "1 d 3 h" (lang {@code duels_ld.tournament.time.*}, so each
 * player reads it in their own language). Minutes round up, at least 1.
 */
public final class TimeText {
    private TimeText() {
    }

    /** The lang key suffix and its numbers for a duration in ms (pure, unit tested). */
    public record Parts(String key, long[] args) {
    }

    public static Parts parts(long ms) {
        long minutes = Math.max(1, (Math.max(0, ms) + 59_999) / 60_000);
        long days = minutes / 1440, hours = (minutes % 1440) / 60, mins = minutes % 60;
        if (days > 0) return hours > 0 ? new Parts("d_h", new long[]{days, hours}) : new Parts("d", new long[]{days});
        if (hours > 0) return mins > 0 ? new Parts("h_min", new long[]{hours, mins}) : new Parts("h", new long[]{hours});
        return new Parts("min", new long[]{mins});
    }

    public static MutableComponent of(long ms) {
        Parts p = parts(ms);
        Object[] args = new Object[p.args().length];
        for (int i = 0; i < args.length; i++) args[i] = p.args()[i];
        return Component.translatable("duels_ld.tournament.time." + p.key(), args);
    }
}
