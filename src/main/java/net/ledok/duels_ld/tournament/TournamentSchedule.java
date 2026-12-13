package net.ledok.duels_ld.tournament;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;
import net.ledok.duels_ld.DuelsLdMod;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Repeating tournaments: {@code config/duels_ld/tournament_schedule.json}. Each entry opens registration
 * {@code registrationHours} before its weekly start time; at the start time the bracket is drawn if at least
 * {@code minPlayers} registered players are online (else postponed 15 min once, then cancelled).
 *
 * <pre>{@code
 * { "zone": "Europe/Kyiv",
 *   "entries": [ { "id": "saturday", "enabled": true, "name": "Saturday Cup", "day": "SATURDAY", "time": "18:00",
 *                  "registrationHours": 6,
 *                  "settings": { "launchMode": "auto", "minPlayers": 8, "damageMultiplier": 0.5, "level": 25 } } ] }
 * }</pre>
 * {@code settings} holds only what differs from {@code tournament.json}'s defaults (any key of {@code /duel tournament set}).
 */
public final class TournamentSchedule {
    public record Entry(String id, boolean enabled, String name, DayOfWeek day, LocalTime time, int registrationHours,
                        JsonObject settings) {
    }

    /** The next occurrence of an entry: when registration opens and when the tournament starts (epoch ms). */
    public record Occurrence(Entry entry, long opensAt, long startsAt) {
    }

    private static ZoneId zone = ZoneId.of("Europe/Kyiv");
    private static List<Entry> entries = new ArrayList<>();

    private TournamentSchedule() {
    }

    private static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("duels_ld").resolve("tournament_schedule.json");
    }

    public static List<Entry> entries() {
        return List.copyOf(entries);
    }

    public static ZoneId zone() {
        return zone;
    }

    public static void load() {
        Path file = file();
        if (!Files.exists(file)) {
            writeExample(file);
            entries = new ArrayList<>();
        }
        List<Entry> out = new ArrayList<>();
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
            zone = root.has("zone") ? ZoneId.of(root.get("zone").getAsString()) : ZoneId.of("Europe/Kyiv");
            JsonArray list = root.has("entries") ? root.getAsJsonArray("entries") : new JsonArray();
            for (JsonElement element : list) {
                JsonObject o = element.getAsJsonObject();
                String id = o.get("id").getAsString();
                try {
                    Entry e = new Entry(id,
                            !o.has("enabled") || o.get("enabled").getAsBoolean(),
                            o.has("name") ? o.get("name").getAsString() : id,
                            DayOfWeek.valueOf(o.get("day").getAsString().toUpperCase(Locale.ROOT)),
                            LocalTime.parse(o.get("time").getAsString()),
                            o.has("registrationHours") ? o.get("registrationHours").getAsInt() : 6,
                            o.has("settings") ? o.getAsJsonObject("settings") : new JsonObject());
                    List<String> problems = problems(e);
                    if (!problems.isEmpty()) {
                        DuelsLdMod.LOGGER.error("[Duels] Tournament schedule '{}' won't run until fixed: {}", id, problems);
                    }
                    out.add(e);
                } catch (IllegalArgumentException | DateTimeException | NullPointerException e) {
                    DuelsLdMod.LOGGER.error("[Duels] Tournament schedule '{}' skipped: {}", id, e.toString());
                }
            }
        } catch (IOException | JsonParseException | IllegalStateException | DateTimeException e) {
            DuelsLdMod.LOGGER.error("[Duels] Couldn't read {}; no scheduled tournaments", file, e);
        }
        entries = out;
        DuelsLdMod.LOGGER.info("[Duels] Tournament schedule: {} entr{} ({})", entries.size(),
                entries.size() == 1 ? "y" : "ies", zone);
    }

    /** The settings an entry's tournaments get: the defaults with the entry's keys applied. Null + log on a bad key. */
    @Nullable
    public static TournamentSettings settingsOf(Entry e) {
        TournamentSettings s = TournamentConfig.defaults();
        for (Map.Entry<String, JsonElement> kv : e.settings().entrySet()) {
            JsonElement v = kv.getValue();
            int itemPlace = TournamentSettings.ITEM_KEYS.indexOf(kv.getKey()) + 1;
            if (itemPlace > 0) {
                // Reward items: a JSON array of item stacks as text, not a text setting.
                List<String> items = new ArrayList<>();
                if (v.isJsonArray()) v.getAsJsonArray().forEach(x -> items.add(x.getAsString()));
                s.setRewardItems(itemPlace, items);
                continue;
            }
            String value;
            if (v.isJsonArray()) {
                List<String> parts = new ArrayList<>();
                v.getAsJsonArray().forEach(x -> parts.add(x.getAsString()));
                value = String.join(",", parts);
            } else {
                value = v.getAsString();
            }
            String error = SettingsEditor.set(s, kv.getKey(), value);
            if (error != null) {
                DuelsLdMod.LOGGER.error("[Duels] Tournament schedule '{}': {} for {} = {}", e.id(), error, kv.getKey(), value);
                return null;
            }
        }
        return s.normalize();
    }

    /** What keeps an entry from running, as lang key suffixes ({@code invalid.*} or {@code schedule.problem.*}). */
    public static List<String> problems(Entry e) {
        List<String> out = new ArrayList<>();
        if (e.registrationHours() < 1 || e.registrationHours() > 24 * 6) out.add("schedule.problem.registration_hours");
        TournamentSettings s = settingsOf(e);
        if (s == null) {
            out.add("schedule.problem.bad_setting");
            return out;
        }
        for (String p : s.validate(-1)) out.add("invalid." + p);
        return out;
    }

    /** The next start of each enabled entry whose registration hasn't closed yet (start in the future). */
    public static List<Occurrence> upcoming(long now) {
        List<Occurrence> out = new ArrayList<>();
        ZonedDateTime at = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(now), zone);
        for (Entry e : entries) {
            if (!e.enabled() || !problems(e).isEmpty()) continue;
            ZonedDateTime start = at.with(TemporalAdjusters.nextOrSame(e.day())).with(e.time()).withSecond(0).withNano(0);
            if (!start.isAfter(at)) start = start.plusWeeks(1);
            long startMs = start.toInstant().toEpochMilli();
            out.add(new Occurrence(e, startMs - e.registrationHours() * 3_600_000L, startMs));
        }
        out.sort(java.util.Comparator.comparingLong(Occurrence::startsAt));
        return out;
    }

    /** The next start of one entry (even when disabled), for the GUI; 0 when it can't be computed. */
    public static long nextStart(Entry e, long now) {
        ZonedDateTime at = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(now), zone);
        ZonedDateTime start = at.with(TemporalAdjusters.nextOrSame(e.day())).with(e.time()).withSecond(0).withNano(0);
        if (!start.isAfter(at)) start = start.plusWeeks(1);
        return start.toInstant().toEpochMilli();
    }

    // ---- editing (the admin panel's Schedule tab); each returns null or an error lang key, and saves on success ----

    @Nullable
    private static Entry find(String id) {
        for (Entry e : entries) {
            if (e.id().equals(id)) return e;
        }
        return null;
    }

    private static void replace(Entry old, Entry updated) {
        entries.set(entries.indexOf(old), updated);
        save();
    }

    /** A new entry, disabled, Saturday 18:00, registration 6 h before, default settings. Returns its id. */
    public static String add() {
        int n = entries.size() + 1;
        while (find("t" + n) != null) n++;
        String id = "t" + n;
        entries.add(new Entry(id, false, "Tournament " + n, DayOfWeek.SATURDAY, LocalTime.of(18, 0), 6, new JsonObject()));
        save();
        return id;
    }

    @Nullable
    public static String remove(String id) {
        Entry e = find(id);
        if (e == null) return "schedule.error.no_entry";
        entries.remove(e);
        save();
        return null;
    }

    /** enabled, name, day (MONDAY…), time (HH:mm), registrationHours. */
    @Nullable
    public static String setMeta(String id, String key, String value) {
        Entry e = find(id);
        if (e == null) return "schedule.error.no_entry";
        String v = value.trim();
        try {
            Entry updated = switch (key) {
                case "enabled" -> new Entry(e.id(), Boolean.parseBoolean(v), e.name(), e.day(), e.time(), e.registrationHours(), e.settings());
                case "name" -> {
                    if (v.isEmpty() || v.length() > 48) throw new IllegalArgumentException();
                    yield new Entry(e.id(), e.enabled(), v, e.day(), e.time(), e.registrationHours(), e.settings());
                }
                case "day" -> new Entry(e.id(), e.enabled(), e.name(), DayOfWeek.valueOf(v.toUpperCase(Locale.ROOT)), e.time(),
                        e.registrationHours(), e.settings());
                case "time" -> new Entry(e.id(), e.enabled(), e.name(), e.day(), LocalTime.parse(v.length() == 4 ? "0" + v : v),
                        e.registrationHours(), e.settings());
                case "registrationHours" -> {
                    int h = Integer.parseInt(v);
                    if (h < 1 || h > 24 * 6) throw new IllegalArgumentException();
                    yield new Entry(e.id(), e.enabled(), e.name(), e.day(), e.time(), h, e.settings());
                }
                default -> null;
            };
            if (updated == null) return "schedule.error.unknown_key";
            if (updated.enabled() && !problems(updated).isEmpty()) return "schedule.error.has_problems";
            replace(e, updated);
            return null;
        } catch (IllegalArgumentException | DateTimeException ex) {
            return "schedule.error.bad_value";
        }
    }

    /**
     * One tournament setting of an entry. The entry keeps only what differs from the defaults ({@code tournament.json}),
     * so later default changes still reach the keys it doesn't set.
     */
    @Nullable
    public static String setSetting(String id, String key, String value) {
        Entry e = find(id);
        if (e == null) return "schedule.error.no_entry";
        TournamentSettings s = settingsOf(e);
        if (s == null) s = TournamentConfig.defaults();
        String error = SettingsEditor.set(s, key, value);
        if (error != null) return "error." + error;
        return store(e, s);
    }

    /** A place's reward items of an entry (the edited list replaces the old one). */
    @Nullable
    public static String setRewardItems(String id, int place, java.util.function.Function<List<String>, String> edit) {
        Entry e = find(id);
        if (e == null) return "schedule.error.no_entry";
        if (place < 1 || place > 4) return "error.reward_place";
        TournamentSettings s = settingsOf(e);
        if (s == null) s = TournamentConfig.defaults();
        List<String> items = new ArrayList<>(s.rewardItems(place));
        String error = edit.apply(items);
        if (error != null) return error;
        s.setRewardItems(place, items);
        return store(e, s);
    }

    /** Validates and saves an entry's settings as the diff from the defaults. */
    @Nullable
    private static String store(Entry e, TournamentSettings s) {
        s.normalize();
        List<String> invalid = s.validate(-1);
        if (!invalid.isEmpty()) return "invalid." + invalid.get(0);
        TournamentSettings base = TournamentConfig.defaults();
        Map<String, String> mine = SettingsEditor.values(s);
        Map<String, String> defaults = SettingsEditor.values(base);
        JsonObject diff = new JsonObject();
        for (Map.Entry<String, String> kv : mine.entrySet()) {
            if (!kv.getValue().equals(defaults.get(kv.getKey()))) diff.addProperty(kv.getKey(), kv.getValue());
        }
        for (int place = 1; place <= 4; place++) {
            List<String> items = s.rewardItems(place);
            if (items.equals(base.rewardItems(place))) continue;
            JsonArray array = new JsonArray();
            items.forEach(array::add);
            diff.add(TournamentSettings.ITEM_KEYS.get(place - 1), array);
        }
        replace(e, new Entry(e.id(), e.enabled(), e.name(), e.day(), e.time(), e.registrationHours(), diff));
        return null;
    }

    @Nullable
    public static String setZone(String value) {
        try {
            zone = ZoneId.of(value.trim());
        } catch (DateTimeException ex) {
            return "schedule.error.bad_zone";
        }
        save();
        return null;
    }

    private static void save() {
        JsonObject root = new JsonObject();
        root.addProperty("zone", zone.getId());
        JsonArray list = new JsonArray();
        for (Entry e : entries) {
            JsonObject o = new JsonObject();
            o.addProperty("id", e.id());
            o.addProperty("enabled", e.enabled());
            o.addProperty("name", e.name());
            o.addProperty("day", e.day().name());
            o.addProperty("time", e.time().toString());
            o.addProperty("registrationHours", e.registrationHours());
            o.add("settings", e.settings().deepCopy());
            list.add(o);
        }
        root.add("entries", list);
        Path file = file();
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            try (Writer writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                new com.google.gson.GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root, writer);
            }
            Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ex) {
            DuelsLdMod.LOGGER.error("[Duels] Couldn't write {}", file, ex);
        }
    }

    private static void writeExample(Path file) {
        try {
            Files.createDirectories(file.getParent());
            try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
                writer.write("""
                        {
                          "zone": "Europe/Kyiv",
                          "entries": [
                            {
                              "id": "saturday",
                              "enabled": false,
                              "name": "Saturday Cup",
                              "day": "SATURDAY",
                              "time": "18:00",
                              "registrationHours": 6,
                              "settings": {
                                "launchMode": "auto",
                                "minPlayers": 4,
                                "bestOf": 3,
                                "level": 25,
                                "damageMultiplier": 1.0
                              }
                            }
                          ]
                        }
                        """);
            }
        } catch (IOException e) {
            DuelsLdMod.LOGGER.error("[Duels] Couldn't write {}", file, e);
        }
    }
}
