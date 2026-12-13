package net.ledok.duels_ld.tournament;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Which placed players get a mail reward and which are still pending (pure, unit tested). A shared 3rd counts as
 * place 3 for both players.
 */
public final class RewardMail {
    private RewardMail() {
    }

    public record Due(UUID player, int place) {
    }

    /** 1 for the champion, 2–4, or 0. A shared 3rd counts as 3 for both. */
    public static int placeOf(Tournament t, UUID id) {
        if (id.equals(t.champion)) return 1;
        if (id.equals(t.second)) return 2;
        if (id.equals(t.third)) return 3;
        if (id.equals(t.fourth)) return t.thirdShared ? 3 : 4;
        return 0;
    }

    /** Every placed player (once) with the place their rewards come from. */
    public static List<Due> placed(Tournament t) {
        List<Due> out = new ArrayList<>();
        for (UUID id : new UUID[]{t.champion, t.second, t.third, t.fourth}) {
            if (id == null || out.stream().anyMatch(d -> d.player().equals(id))) continue;
            out.add(new Due(id, placeOf(t, id)));
        }
        return out;
    }

    /** Finished, placed, the place has coins or items, and not mailed yet. */
    public static List<Due> pending(Tournament t) {
        List<Due> out = new ArrayList<>();
        if (t.state != Tournament.State.FINISHED || t.settings == null) return out;
        for (Due d : placed(t)) {
            if (d.place() > 0 && t.settings.hasMailReward(d.place()) && !t.mailed.contains(d.player())) out.add(d);
        }
        return out;
    }

    /** Records a sent mail; false when it was already recorded. */
    public static boolean markMailed(Tournament t, UUID player) {
        if (t.mailed.contains(player)) return false;
        t.mailed.add(player);
        return true;
    }
}
