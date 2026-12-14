package net.ledok.duels_ld.tournament;

import net.ledok.duels_ld.integration.EdenBridge;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Tournament cards for Eden's hub (Activities' Events block and Home's "needs attention" row, Eden 1.3.163+): one per
 * open or running tournament, and the next scheduled ones before their registration opens.
 */
final class TournamentEvents implements EdenBridge.EventSource {
    /** Scheduled tournaments are shown this long before registration opens. */
    private static final long SHOW_AHEAD_MS = 7L * 24 * 3_600_000L;
    /** Home card for "your match is next" while the viewer's pairing is ready this close to its start. */

    @Override
    public List<EdenBridge.EventCard> events(ServerPlayer viewer) {
        List<EdenBridge.EventCard> out = new ArrayList<>();
        List<Tournament> open = TournamentManager.open();
        for (Tournament t : open) {
            if (t.state != Tournament.State.DRAFT) out.add(card(t, viewer));
        }
        long now = System.currentTimeMillis();
        for (TournamentSchedule.Occurrence o : TournamentSchedule.upcoming(now)) {
            if (out.size() >= 6) break;
            if (now >= o.opensAt() || o.opensAt() - now > SHOW_AHEAD_MS) continue;
            if (open.stream().anyMatch(t -> o.entry().id().equals(t.scheduleId) && t.scheduledFor == o.startsAt())) continue;
            out.add(upcoming(o));
        }
        return out;
    }

    private static EdenBridge.EventCard upcoming(TournamentSchedule.Occurrence o) {
        TournamentSettings s = TournamentSchedule.settingsOf(o.entry());
        int min = s == null ? 0 : s.minPlayers;
        int max = s == null ? 0 : s.maxParticipants;
        Component status = tr("event.status.upcoming", o.entry().registrationHours())
                .append(s == null ? Component.empty() : facts(s));
        return new EdenBridge.EventCard("schedule:" + o.entry().id(), tr("event.title", o.entry().name()), status,
                o.startsAt(), 0, min, max, false, null, null, List.of());
    }

    private static EdenBridge.EventCard card(Tournament t, ServerPlayer viewer) {
        UUID id = viewer.getUUID();
        boolean entered = t.isEntered(id) && !t.withdrawn.contains(id);
        // In another tournament: no Register here (LeDok's one-at-a-time rule).
        Tournament other = entered ? null : TournamentManager.of(id);
        int registered = 0;
        for (Tournament.Entrant e : t.entrants) {
            if (!t.withdrawn.contains(e.id)) registered++;
        }
        List<EdenBridge.EventAction> actions = new ArrayList<>();
        MutableComponent status;
        Component home = null;
        String homeAction = null;
        Series mine = t.bracket == null || !entered ? null : t.bracket.current(id);
        if (t.state == Tournament.State.REGISTRATION) {
            status = tr("event.status.registration");
            if (entered) {
                actions.add(new EdenBridge.EventAction("leave", tr("event.action.leave"), tr("event.action.leave.hint")));
            } else if (other != null) {
                status.append(" · ").append(tr("event.status.in_other", other.displayName()));
            } else if (KickRule.isBanned(t, id)) {
                status.append(" · ").append(tr("event.status.blocked"));
            } else {
                actions.add(new EdenBridge.EventAction("register", tr("event.action.register"), null));
                home = tr("event.home.registration", t.displayName());
                homeAction = "register";
            }
        } else if (mine != null && mine.status == Series.Status.CONFIRMING) {
            status = tr("event.status.your_ready", mine.id);
            actions.add(new EdenBridge.EventAction("accept", tr("event.action.accept"), null));
            actions.add(new EdenBridge.EventAction("decline", tr("event.action.decline"), null));
            home = tr("event.home.ready", mine.id);
            homeAction = "accept";
        } else if (mine != null && (mine.status == Series.Status.PICKING || mine.status == Series.Status.IN_PROGRESS)) {
            status = tr("event.status.your_fight", mine.id);
        } else if (mine != null && mine.isPlayable()) {
            status = tr("event.status.your_next", mine.id);
            if (t.settings.launchMode == TournamentSettings.LaunchMode.AUTO && t.state == Tournament.State.RUNNING) {
                home = tr("event.home.next", mine.id);
                homeAction = "bracket";
            }
        } else {
            int round = t.bracket == null ? 0 : t.bracket.currentRound();
            status = t.bracket == null ? tr("state." + t.state.name().toLowerCase(Locale.ROOT))
                    : tr("event.status.running", TournamentManager.roundName(round, t.bracket.roundCount()));
            if (t.state == Tournament.State.PAUSED) status.append(" · ").append(tr("state.paused"));
        }
        status.append(facts(t.settings));
        actions.add(new EdenBridge.EventAction("bracket", tr("event.action.bracket"), null));
        long startsAt = t.state == Tournament.State.REGISTRATION ? t.startsAt : 0L;
        return new EdenBridge.EventCard(t.id, tr("event.title", t.displayName()), status, startsAt, registered,
                t.settings.minPlayers, t.settings.maxParticipants, entered, home, homeAction, actions);
    }

    /** " · Bo3 · level 25 · damage ×0.5" (damage only when not 1). */
    private static MutableComponent facts(TournamentSettings s) {
        MutableComponent out = Component.literal(" · Bo" + s.bestOf);
        out.append(" · ").append(tr("event.fact.level", s.level));
        if (s.damageMultiplier != 1.0) {
            out.append(" · ").append(tr("event.fact.damage", trim(s.damageMultiplier)));
        }
        if (s.ownGear) out.append(" · ").append(tr("event.fact.own_gear"));
        return out;
    }

    private static String trim(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
    }

    @Override
    public void action(ServerPlayer player, String event, String action) {
        Tournament t = TournamentManager.get(event);
        if (t == null || t.state.isOver()) {
            player.sendSystemMessage(tr("error.none").withStyle(ChatFormatting.RED));
            return;
        }
        TournamentManager.Result result = switch (action) {
            case "register" -> TournamentManager.join(player, t);
            case "leave" -> TournamentManager.leave(player.server, player, t);
            case "accept" -> TournamentManager.ready(player, true);
            case "decline" -> TournamentManager.ready(player, false);
            case "bracket" -> {
                if (!BracketSync.open(player, t)) {
                    TournamentManager.describe(t).forEach(player::sendSystemMessage);
                }
                yield null;
            }
            default -> null;
        };
        if (result != null) {
            player.sendSystemMessage(result.message().copy().withStyle(result.ok() ? ChatFormatting.GREEN : ChatFormatting.RED));
            // A change already marks the cards dirty when it saves; a refusal means this player's card was out of date.
            if (!result.ok()) TournamentManager.eventsChanged();
        }
    }

    private static MutableComponent tr(String key, Object... args) {
        return Component.translatable("duels_ld.tournament." + key, args);
    }
}
