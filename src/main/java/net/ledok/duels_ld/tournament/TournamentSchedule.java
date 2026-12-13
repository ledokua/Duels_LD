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
    private static List<Entry> entries = List.of();

    private TournamentSchedule() {
    }

    private static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("duels_ld").resolve("tournament_schedule.json");
    }

    public static List<Entry> entries() {
        return entries;
    }

    public static void load() {
        Path file = file();
        if (!Files.exists(file)) {
            writeExample(file);
            entries = List.of();
            return;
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
                    String problem = check(e);
                    if (problem != null) {
                        DuelsLdMod.LOGGER.error("[Duels] Tournament schedule '{}' skipped: {}", id, problem);
                        continue;
                    }
                    out.add(e);
                } catch (IllegalArgumentException | DateTimeException | NullPointerException e) {
                    DuelsLdMod.LOGGER.error("[Duels] Tournament schedule '{}' skipped: {}", id, e.toString());
                }
            }
        } catch (IOException | JsonParseException | IllegalStateException | DateTimeException e) {
            DuelsLdMod.LOGGER.error("[Duels] Couldn't read {}; no scheduled tournaments", file, e);
        }
        entries = List.copyOf(out);
        DuelsLdMod.LOGGER.info("[Duels] Tournament schedule: {} entr{} ({})", entries.size(),
                entries.size() == 1 ? "y" : "ies", zone);
    }

    /** The settings an entry's tournaments get: the defaults with the entry's keys applied. Null + log on a bad key. */
    @Nullable
    public static TournamentSettings settingsOf(Entry e) {
        TournamentSettings s = TournamentConfig.defaults();
        for (Map.Entry<String, JsonElement> kv : e.settings().entrySet()) {
            JsonElement v = kv.getValue();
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

    @Nullable
    private static String check(Entry e) {
        if (e.registrationHours() < 1 || e.registrationHours() > 24 * 6) return "registrationHours must be 1..144";
        TournamentSettings s = settingsOf(e);
        if (s == null) return "bad setting";
        List<String> problems = s.validate(-1);
        return problems.isEmpty() ? null : "invalid " + problems;
    }

    /** The next start of each enabled entry whose registration hasn't closed yet (start in the future). */
    public static List<Occurrence> upcoming(long now) {
        List<Occurrence> out = new ArrayList<>();
        ZonedDateTime at = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(now), zone);
        for (Entry e : entries) {
            if (!e.enabled()) continue;
            ZonedDateTime start = at.with(TemporalAdjusters.nextOrSame(e.day())).with(e.time()).withSecond(0).withNano(0);
            if (!start.isAfter(at)) start = start.plusWeeks(1);
            long startMs = start.toInstant().toEpochMilli();
            out.add(new Occurrence(e, startMs - e.registrationHours() * 3_600_000L, startMs));
        }
        out.sort(java.util.Comparator.comparingLong(Occurrence::startsAt));
        return out;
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
