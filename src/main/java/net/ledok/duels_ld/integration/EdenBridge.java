package net.ledok.duels_ld.integration;

import net.fabricmc.loader.api.FabricLoader;
import net.ledok.duels_ld.DuelsLdMod;
import net.ledok.eden_ld.api.hub.EdenPartyApi;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiConsumer;

/**
 * Thin, optional bridge to Eden_LD, which owns parties and blocks damage between partymates and
 * guildmates. Eden_LD is a soft dependency: every method here checks {@link #isAvailable()} first,
 * and the Eden classes are only touched inside {@link Impl}, so nothing links against Eden when it
 * is absent. Server thread only.
 */
public final class EdenBridge {
    /** The single suspension reason Duels uses; Eden stacks reasons, so one per mod is enough. */
    public static final ResourceLocation MATCH_REASON = ResourceLocation.fromNamespaceAndPath(DuelsLdMod.MOD_ID, "match");

    private static final boolean AVAILABLE = FabricLoader.getInstance().isModLoaded("eden_ld");

    private EdenBridge() {
    }

    public static boolean isAvailable() {
        return AVAILABLE;
    }

    /** Snapshot of an Eden party; never cache it (members and leader change). */
    public record Party(UUID id, String name, UUID leader, List<UUID> members) {
    }

    public static Optional<Party> getParty(MinecraftServer server, UUID player) {
        return AVAILABLE ? Impl.getParty(server, player) : Optional.empty();
    }

    /**
     * Lets partymates and guildmates hurt each other for the length of a match. Duels' own team
     * rules decide who may hit whom while this is in effect.
     */
    public static void suspendProtection(ServerPlayer player) {
        if (AVAILABLE && player != null) {
            Impl.suspend(player);
        }
    }

    public static void resumeProtection(ServerPlayer player) {
        if (AVAILABLE && player != null) {
            Impl.resume(player);
        }
    }

    /**
     * Whether the player accepts personal wager challenges (Eden hub setting
     * {@code duels_ld:wager.personal_challenges}). True until Eden's settings API is available.
     */
    public static boolean personalChallengesAllowed(MinecraftServer server, UUID player) {
        return !AVAILABLE || Impl.setting(server, player, "duels_ld:wager.personal_challenges", true);
    }

    /** Whether the player turned off the "you'll lose your stake" popup (Eden hub setting). */
    public static boolean skipLossWarning(MinecraftServer server, UUID player) {
        return AVAILABLE && Impl.setting(server, player, "duels_ld:wager.skip_loss_warning", false);
    }

    /** Eden's setter for hub settings, when this Eden version has one (looked up once). */
    private static java.lang.reflect.Method settingSetter;
    private static boolean setterLooked;

    private static java.lang.reflect.Method setter() {
        if (!setterLooked) {
            setterLooked = true;
            if (AVAILABLE) {
                try {
                    settingSetter = Class.forName("net.ledok.eden_ld.api.hub.EdenSettingsApi")
                        .getMethod("setBoolean", MinecraftServer.class, UUID.class, String.class, boolean.class);
                } catch (ReflectiveOperationException ignored) {
                    settingSetter = null;
                }
            }
        }
        return settingSetter;
    }

    /** Whether "don't ask again" can be stored (Eden has a settings setter). */
    public static boolean canSetSkipLossWarning() {
        return setter() != null;
    }

    /** Stores the "skip the loss warning" hub setting; false when Eden can't. */
    public static boolean setSkipLossWarning(MinecraftServer server, UUID player, boolean skip) {
        java.lang.reflect.Method method = setter();
        if (method == null) {
            return false;
        }
        try {
            method.invoke(null, server, player, "duels_ld:wager.skip_loss_warning", skip);
            return true;
        } catch (ReflectiveOperationException e) {
            return false;
        }
    }

    /**
     * Files a complaint in Eden's Moderation → Reports. Returns the report id, or -1 when Eden
     * refused it (blank text, rate limit) or isn't there.
     */
    public static long report(MinecraftServer server, UUID reporter, String reference, String text, List<String> log) {
        return AVAILABLE ? Impl.report(server, reporter, reference, text, log) : -1;
    }

    /** Calls {@code listener(partyId, player)} on every Eden party join or leave (kicks and disbands included). */
    public static void onMembershipChange(BiConsumer<UUID, UUID> listener) {
        if (AVAILABLE) {
            Impl.listen(listener);
        }
    }

    // ── Rental builds (ranked duels; Eden 1.3.120+) ─────────────────────────

    /** A rental pick: a preset kit id and the spells for its book. */
    public record Pick(String kitId, List<String> spells) {
    }

    private static final boolean RENTAL = AVAILABLE && hasClass("net.ledok.eden_ld.api.rental.EdenRentalApi$PickerRequest");

    private static boolean hasClass(String name) {
        try {
            Class.forName(name, false, EdenBridge.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    /** Whether Eden can lend rental builds and show its picker (Eden 1.3.120+). */
    public static boolean rentalAvailable() {
        return RENTAL;
    }

    /** The kit ids offered at this level; empty without Eden rental. */
    public static List<String> rentalPresets(int level) {
        return RENTAL ? Impl.presets(level) : List.of();
    }

    /**
     * Opens Eden's rental picker. {@code onPick} gets each validated pick, {@code onClose} runs when the player
     * closes it without picking. False when it couldn't open.
     */
    public static boolean openRentalPicker(ServerPlayer player, int level, net.minecraft.network.chat.Component title,
                                           net.minecraft.network.chat.Component subtitle, @org.jetbrains.annotations.Nullable Pick current,
                                           long deadlineMs, java.util.function.Consumer<Pick> onPick, Runnable onClose) {
        return RENTAL && player != null && Impl.open(player, level, title, subtitle, current, deadlineMs, onPick, onClose);
    }

    public static void closeRentalPicker(ServerPlayer player) {
        if (RENTAL && player != null) {
            Impl.close(player);
        }
    }

    /** The preset recommended for the player's skill-tree class, with its spells; null without presets. */
    public static @org.jetbrains.annotations.Nullable Pick recommendedRental(ServerPlayer player, int level) {
        return RENTAL ? Impl.recommended(player, level) : null;
    }

    /** Lends the pick for the session; false (nothing changed) when Eden refused. */
    public static boolean beginRental(ServerPlayer player, String session, Pick pick) {
        return RENTAL && Impl.begin(player, session, pick);
    }

    /** Ends the player's rental, now or (offline) at their next login. */
    public static void endRental(MinecraftServer server, UUID player) {
        if (RENTAL) {
            Impl.end(server, player);
        }
    }

    public static String rentalClass(String kitId) {
        return RENTAL ? Impl.classOf(kitId) : "";
    }

    public static int rentalLevel(String kitId) {
        return RENTAL ? Impl.kitLevel(kitId) : -1;
    }

    // ── Tournaments: picker bans, allowed kits, per-session skill tree (Eden 1.3.159+); click prompts (1.3.148+) ──

    private static final boolean TOURNEY = RENTAL && hasClass("net.ledok.eden_ld.api.rental.EdenRentalApi$BanRequest");
    private static final boolean PROMPTS = AVAILABLE && hasClass("net.ledok.eden_ld.api.prompt.EdenClickPrompts");
    /** Eden 1.3.162+: Moderation sections and the public staff-log call. */
    private static final boolean SECTIONS = AVAILABLE && hasMethod("net.ledok.eden_ld.api.hub.EdenModerationApi",
            "registerSection", String.class, String.class);

    /** Eden 1.3.170+: {@code audit(modId, ...)}; older Eden only has the 5-argument call. */
    private static final boolean AUDIT_MOD_ID = SECTIONS && hasMethod("net.ledok.eden_ld.api.hub.EdenModerationApi",
            "audit", String.class, net.minecraft.server.MinecraftServer.class, ServerPlayer.class, String.class,
            java.util.UUID.class, String.class);

    private static boolean hasMethod(String cls, String name, Class<?>... args) {
        try {
            Class.forName(cls, false, EdenBridge.class.getClassLoader()).getMethod(name, args);
            return true;
        } catch (ReflectiveOperationException | LinkageError e) {
            return false;
        }
    }

    /** Eden with {@code EdenRentalApi.beginOwnCopy}: own-gear tournaments fight in copies (LeDok's D3). */
    private static final boolean OWN_COPY = RENTAL && hasMethod("net.ledok.eden_ld.api.rental.EdenRentalApi",
            "beginOwnCopy", ServerPlayer.class, String.class, boolean.class);

    public static boolean ownCopyAvailable() {
        return OWN_COPY;
    }

    /**
     * Stashes the player's own items and gives them copies, marked as the session's rental items; {@code end} gives
     * the untouched originals back. False when it couldn't (nothing changed).
     */
    public static boolean beginOwnCopy(ServerPlayer player, String session, boolean keepSkillTree) {
        if (!OWN_COPY) return false;
        try {
            return (boolean) net.ledok.eden_ld.api.rental.EdenRentalApi.class
                    .getMethod("beginOwnCopy", ServerPlayer.class, String.class, boolean.class)
                    .invoke(null, player, session, keepSkillTree);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            net.ledok.duels_ld.DuelsLdMod.LOGGER.warn("[Duels] Eden beginOwnCopy failed: {}", e.toString());
            return false;
        }
    }

    // ---- hub events (Eden 1.3.163+) ----

    private static final boolean EVENTS = AVAILABLE && hasClass("net.ledok.eden_ld.api.hub.EdenEventsApi$Provider");

    /** One card in Eden's hub (mirrors {@code EdenEventsApi.Event}, so callers don't need Eden). */
    public record EventCard(String id, net.minecraft.network.chat.Component title, net.minecraft.network.chat.Component status,
                            long startsAt, int registered, int minPlayers, int maxPlayers, boolean joined,
                            @org.jetbrains.annotations.Nullable net.minecraft.network.chat.Component home,
                            @org.jetbrains.annotations.Nullable String homeAction, List<EventAction> actions) {
    }

    public record EventAction(String id, net.minecraft.network.chat.Component label,
                              @org.jetbrains.annotations.Nullable net.minecraft.network.chat.Component tooltip) {
    }

    public interface EventSource {
        List<EventCard> events(ServerPlayer viewer);

        void action(ServerPlayer player, String event, String action);
    }

    public static void registerEvents(EventSource source) {
        if (EVENTS) Events.register(source);
    }

    /** Something on the cards changed: Eden sends everyone's list again. */
    public static void eventsChanged(net.minecraft.server.MinecraftServer server) {
        if (!EVENTS) return;
        try {
            Events.changed(server);
        } catch (RuntimeException | LinkageError e) {
            net.ledok.duels_ld.DuelsLdMod.LOGGER.warn("[Duels] Eden hub events update failed: {}", e.toString());
        }
    }

    private static final class Events {
        static void register(EventSource source) {
            net.ledok.eden_ld.api.hub.EdenEventsApi.register("duels_ld", new net.ledok.eden_ld.api.hub.EdenEventsApi.Provider() {
                @Override
                public List<net.ledok.eden_ld.api.hub.EdenEventsApi.Event> events(ServerPlayer viewer) {
                    List<net.ledok.eden_ld.api.hub.EdenEventsApi.Event> out = new java.util.ArrayList<>();
                    for (EventCard c : source.events(viewer)) {
                        List<net.ledok.eden_ld.api.hub.EdenEventsApi.Action> actions = new java.util.ArrayList<>();
                        for (EventAction a : c.actions()) {
                            actions.add(new net.ledok.eden_ld.api.hub.EdenEventsApi.Action(a.id(), a.label(), a.tooltip()));
                        }
                        out.add(new net.ledok.eden_ld.api.hub.EdenEventsApi.Event(c.id(), c.title(), c.status(), c.startsAt(),
                                c.registered(), c.minPlayers(), c.maxPlayers(), c.joined(), c.home(), c.homeAction(), actions));
                    }
                    return out;
                }

                @Override
                public void action(ServerPlayer player, String event, String action) {
                    source.action(player, event, action);
                }
            });
        }

        static void changed(net.minecraft.server.MinecraftServer server) {
            net.ledok.eden_ld.api.hub.EdenEventsApi.changed(server);
        }
    }

    public static boolean sectionsAvailable() {
        return SECTIONS;
    }

    /** Registers Duels' tournament section in Eden's Moderation window (server side: who may see it). */
    public static void registerModerationSection(String id, String node) {
        if (SECTIONS) Sections.register(id, node);
    }

    /** A confirmed staff action into Eden's staff log ({@code action} = "tournament.verb"). */
    public static void staffAudit(net.minecraft.server.MinecraftServer server, @org.jetbrains.annotations.Nullable ServerPlayer staff,
                                  String action, @org.jetbrains.annotations.Nullable java.util.UUID target, String detail) {
        if (!SECTIONS) return;
        try {
            Sections.audit(server, staff, action, target, detail);
        } catch (RuntimeException | LinkageError e) {
            net.ledok.duels_ld.DuelsLdMod.LOGGER.warn("[Duels] Eden staff log failed: {}", e.toString());
        }
    }

    private static final class Sections {
        static void register(String id, String node) {
            net.ledok.eden_ld.api.hub.EdenModerationApi.registerSection(id, node);
        }

        static void audit(net.minecraft.server.MinecraftServer server, ServerPlayer staff, String action, java.util.UUID target, String detail) {
            if (AUDIT_MOD_ID) {
                net.ledok.eden_ld.api.hub.EdenModerationApi.audit(net.ledok.duels_ld.DuelsLdMod.MOD_ID, server, staff, action, target, detail);
            } else {
                legacyAudit(server, staff, action, target, detail);
            }
        }

        @SuppressWarnings("deprecation")
        private static void legacyAudit(net.minecraft.server.MinecraftServer server, ServerPlayer staff, String action, java.util.UUID target, String detail) {
            net.ledok.eden_ld.api.hub.EdenModerationApi.audit(server, staff, action, target, detail);
        }
    }

    // ── Reward mail (Eden 1.3.165+, stored by Economy_LD) ──

    /** Eden's {@code EdenMailApi.PARTIAL} (1.3.170): some parts of a split reward arrived, don't resend it. */
    public static final long MAIL_PARTIAL = -2L;

    private static final boolean MAIL = AVAILABLE && hasClass("net.ledok.eden_ld.api.hub.EdenMailApi$Reward");

    /** Eden with reward mail that can send now (Economy_LD there and up). False with no or an older Eden. */
    public static boolean mailAvailable() {
        if (!MAIL) return false;
        try {
            return Mail.available();
        } catch (RuntimeException | LinkageError e) {
            net.ledok.duels_ld.DuelsLdMod.LOGGER.warn("[Duels] Eden mail check failed: {}", e.toString());
            return false;
        }
    }

    /**
     * Mails items and LC to a player (online or not). The future gives the mail id (all of it arrived), -1 when nothing
     * was sent, or {@link #MAIL_PARTIAL} (Eden 1.3.170+) when some parts arrived and a later one failed; it completes
     * OFF the server thread. Title and body are Duels lang keys, {@code args} their %s values.
     */
    public static java.util.concurrent.CompletableFuture<Long> sendRewardMail(UUID to, String sender, String titleKey,
            @org.jetbrains.annotations.Nullable String bodyKey, List<String> args, List<net.minecraft.world.item.ItemStack> items,
            long coins, int expiryDays, String note) {
        if (!MAIL) return java.util.concurrent.CompletableFuture.completedFuture(-1L);
        try {
            return Mail.send(to, sender, titleKey, bodyKey, args, items, coins, expiryDays, note);
        } catch (RuntimeException | LinkageError e) {
            net.ledok.duels_ld.DuelsLdMod.LOGGER.warn("[Duels] Eden mail failed: {}", e.toString());
            return java.util.concurrent.CompletableFuture.completedFuture(-1L);
        }
    }

    /** Only loaded when {@link #MAIL} is true, so an older Eden never links against the mail API. */
    private static final class Mail {
        static boolean available() {
            return net.ledok.eden_ld.api.hub.EdenMailApi.available();
        }

        static java.util.concurrent.CompletableFuture<Long> send(UUID to, String sender, String titleKey, String bodyKey,
                List<String> args, List<net.minecraft.world.item.ItemStack> items, long coins, int expiryDays, String note) {
            return net.ledok.eden_ld.api.hub.EdenMailApi.sendReward(new net.ledok.eden_ld.api.hub.EdenMailApi.Reward(
                    to, sender, titleKey, bodyKey, List.copyOf(args), List.copyOf(items), coins, expiryDays, note));
        }
    }

    /** Eden 1.3.159+: ban picker, allowed kits per picker, and the skill-tree choice per rental. */
    public static boolean tournamentPicksAvailable() {
        return TOURNEY;
    }

    /**
     * The rental picker limited to {@code allowed} kits (null = all). Before Eden 1.3.159 the limit is ignored, so the
     * caller must re-check the pick.
     */
    public static boolean openRentalPicker(ServerPlayer player, int level, net.minecraft.network.chat.Component title,
                                           net.minecraft.network.chat.Component subtitle, @org.jetbrains.annotations.Nullable Pick current,
                                           long deadlineMs, @org.jetbrains.annotations.Nullable List<String> allowed,
                                           java.util.function.Consumer<Pick> onPick, Runnable onClose) {
        if (TOURNEY && player != null) {
            return Tourney.open(player, level, title, subtitle, current, deadlineMs, allowed, onPick, onClose);
        }
        return openRentalPicker(player, level, title, subtitle, current, deadlineMs, onPick, onClose);
    }

    /** Opens the ban picker; false (skip the bans) before Eden 1.3.159, on an older client, or with no kits. */
    public static boolean openBanPicker(ServerPlayer player, int level, net.minecraft.network.chat.Component title,
                                        net.minecraft.network.chat.Component subtitle, int bans,
                                        @org.jetbrains.annotations.Nullable List<String> allowed, long deadlineMs,
                                        java.util.function.Consumer<List<String>> onBans, Runnable onClose) {
        return TOURNEY && player != null && Tourney.ban(player, level, title, subtitle, bans, allowed, deadlineMs, onBans, onClose);
    }

    /** Lends the pick; {@code keepSkillTree} overrides Eden's rental.json for this session (1.3.159+, else ignored). */
    public static boolean beginRental(ServerPlayer player, String session, Pick pick, boolean keepSkillTree) {
        if (TOURNEY) {
            return Tourney.begin(player, session, pick, keepSkillTree);
        }
        return beginRental(player, session, pick);
    }

    /** Ends an online player's rental now; {@code health} NaN leaves health as it is (Eden 1.3.133+). */
    public static void endRentalKeepHealth(ServerPlayer player) {
        if (TOURNEY && player != null) {
            Tourney.end(player);
        } else if (player != null) {
            endRental(player.server, player.getUUID());
        }
    }

    public static boolean promptsAvailable(ServerPlayer player) {
        return PROMPTS && player != null && Prompts.supported(player);
    }

    /** Shows (or updates) an on-screen click prompt; false when the client can't show it (use the chat fallback). */
    public static boolean showPrompt(ServerPlayer player, net.minecraft.resources.ResourceLocation id,
                                     net.minecraft.network.chat.Component title,
                                     @org.jetbrains.annotations.Nullable net.minecraft.network.chat.Component subtitle, boolean danger) {
        return PROMPTS && player != null && Prompts.show(player, id, title, subtitle, danger);
    }

    public static void hidePrompt(ServerPlayer player, net.minecraft.resources.ResourceLocation id) {
        if (PROMPTS && player != null) {
            Prompts.hide(player, id);
        }
    }

    /** One handler for presses of this namespace's prompts (call once at init). */
    public static void onPromptPressed(String namespace, BiConsumer<ServerPlayer, net.minecraft.resources.ResourceLocation> handler) {
        if (PROMPTS) {
            Prompts.listen(namespace, handler);
        }
    }

    private static final class Tourney {
        static boolean open(ServerPlayer player, int level, net.minecraft.network.chat.Component title,
                            net.minecraft.network.chat.Component subtitle, Pick current, long deadlineMs, List<String> allowed,
                            java.util.function.Consumer<Pick> onPick, Runnable onClose) {
            var api = new net.ledok.eden_ld.api.rental.EdenRentalApi.PickerRequest(level, title, subtitle,
                current == null ? null : new net.ledok.eden_ld.api.rental.EdenRentalApi.Pick(current.kitId(), current.spells()),
                deadlineMs, pick -> onPick.accept(new Pick(pick.kitId(), pick.spells())), onClose, allowed);
            return net.ledok.eden_ld.api.rental.EdenRentalApi.openPicker(player, api);
        }

        static boolean ban(ServerPlayer player, int level, net.minecraft.network.chat.Component title,
                           net.minecraft.network.chat.Component subtitle, int bans, List<String> allowed, long deadlineMs,
                           java.util.function.Consumer<List<String>> onBans, Runnable onClose) {
            var api = new net.ledok.eden_ld.api.rental.EdenRentalApi.BanRequest(level, title, subtitle, bans, allowed,
                deadlineMs, onBans, onClose);
            return net.ledok.eden_ld.api.rental.EdenRentalApi.openBanPicker(player, api);
        }

        static void end(ServerPlayer player) {
            net.ledok.eden_ld.api.rental.EdenRentalApi.end(player, Float.NaN);
        }

        static boolean begin(ServerPlayer player, String session, Pick pick, boolean keepSkillTree) {
            return net.ledok.eden_ld.api.rental.EdenRentalApi.begin(player, session,
                new net.ledok.eden_ld.api.rental.EdenRentalApi.Pick(pick.kitId(), pick.spells()), keepSkillTree);
        }
    }

    private static final class Prompts {
        static boolean supported(ServerPlayer player) {
            return net.ledok.eden_ld.api.prompt.EdenClickPrompts.isSupported(player);
        }

        static boolean show(ServerPlayer player, net.minecraft.resources.ResourceLocation id, net.minecraft.network.chat.Component title,
                            net.minecraft.network.chat.Component subtitle, boolean danger) {
            var prompt = net.ledok.eden_ld.api.prompt.EdenClickPrompts.Prompt.of(id, title)
                .withStyle(danger ? net.ledok.eden_ld.api.prompt.EdenClickPrompts.Style.DANGER
                    : net.ledok.eden_ld.api.prompt.EdenClickPrompts.Style.PRIMARY);
            if (subtitle != null) {
                prompt = prompt.withSubtitle(subtitle);
            }
            return net.ledok.eden_ld.api.prompt.EdenClickPrompts.show(player, prompt);
        }

        static void hide(ServerPlayer player, net.minecraft.resources.ResourceLocation id) {
            net.ledok.eden_ld.api.prompt.EdenClickPrompts.hide(player, id);
        }

        static void listen(String namespace, BiConsumer<ServerPlayer, net.minecraft.resources.ResourceLocation> handler) {
            net.ledok.eden_ld.api.prompt.EdenClickPrompts.onPressed(namespace, handler::accept);
        }
    }

    private static final class Impl {
        static Optional<Party> getParty(MinecraftServer server, UUID player) {
            return EdenPartyApi.getParty(server, player)
                .map(info -> new Party(info.id(), info.name(), info.leader(), List.copyOf(info.members())));
        }

        static void suspend(ServerPlayer player) {
            EdenPartyApi.suspendFriendlyFireProtection(player, MATCH_REASON);
        }

        static void resume(ServerPlayer player) {
            EdenPartyApi.resumeFriendlyFireProtection(player, MATCH_REASON);
        }

        static boolean setting(MinecraftServer server, UUID player, String key, boolean def) {
            return net.ledok.eden_ld.api.hub.EdenSettingsApi.getBoolean(server, player, key, def);
        }

        static long report(MinecraftServer server, UUID reporter, String reference, String text, List<String> log) {
            return net.ledok.eden_ld.api.hub.EdenModerationApi.report(server, reporter, "duels_ld:wager", reference, text, log);
        }

        static List<String> presets(int level) {
            return net.ledok.eden_ld.api.rental.EdenRentalApi.presets(level);
        }

        static boolean open(ServerPlayer player, int level, net.minecraft.network.chat.Component title,
                            net.minecraft.network.chat.Component subtitle, Pick current, long deadlineMs,
                            java.util.function.Consumer<Pick> onPick, Runnable onClose) {
            var api = new net.ledok.eden_ld.api.rental.EdenRentalApi.PickerRequest(level, title, subtitle,
                current == null ? null : new net.ledok.eden_ld.api.rental.EdenRentalApi.Pick(current.kitId(), current.spells()),
                deadlineMs, pick -> onPick.accept(new Pick(pick.kitId(), pick.spells())), onClose);
            return net.ledok.eden_ld.api.rental.EdenRentalApi.openPicker(player, api);
        }

        static void close(ServerPlayer player) {
            net.ledok.eden_ld.api.rental.EdenRentalApi.closePicker(player);
        }

        static Pick recommended(ServerPlayer player, int level) {
            var pick = net.ledok.eden_ld.api.rental.EdenRentalApi.recommended(player, level);
            return pick == null ? null : new Pick(pick.kitId(), pick.spells());
        }

        static boolean begin(ServerPlayer player, String session, Pick pick) {
            return net.ledok.eden_ld.api.rental.EdenRentalApi.begin(player, session,
                new net.ledok.eden_ld.api.rental.EdenRentalApi.Pick(pick.kitId(), pick.spells()));
        }

        static void end(MinecraftServer server, UUID player) {
            net.ledok.eden_ld.api.rental.EdenRentalApi.end(server, player);
        }

        static String classOf(String kitId) {
            return net.ledok.eden_ld.api.rental.EdenRentalApi.classOf(kitId);
        }

        static int kitLevel(String kitId) {
            return net.ledok.eden_ld.api.rental.EdenRentalApi.kitLevel(kitId);
        }

        static void listen(BiConsumer<UUID, UUID> listener) {
            EdenPartyApi.addMembershipListener(new EdenPartyApi.MembershipListener() {
                @Override
                public void onJoin(UUID partyId, UUID player) {
                    listener.accept(partyId, player);
                }

                @Override
                public void onLeave(UUID partyId, UUID player) {
                    listener.accept(partyId, player);
                }
            });
        }
    }
}
