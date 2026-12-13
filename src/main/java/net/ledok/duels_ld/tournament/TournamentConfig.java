package net.ledok.duels_ld.tournament;

import com.google.gson.JsonParseException;
import net.fabricmc.loader.api.FabricLoader;
import net.ledok.duels_ld.DuelsLdMod;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** The default settings for new tournaments: {@code config/duels_ld/tournament.json}. Created with defaults if missing. */
public final class TournamentConfig {
    private static TournamentSettings defaults = new TournamentSettings();

    private TournamentConfig() {
    }

    private static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("duels_ld").resolve("tournament.json");
    }

    public static TournamentSettings defaults() {
        return defaults.copy().normalize();
    }

    public static void load() {
        Path file = file();
        if (!Files.exists(file)) {
            defaults = new TournamentSettings().normalize();
            save();
            return;
        }
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            TournamentSettings loaded = TournamentStore.GSON.fromJson(reader, TournamentSettings.class);
            defaults = loaded != null ? loaded.normalize() : new TournamentSettings();
        } catch (IOException | JsonParseException e) {
            DuelsLdMod.LOGGER.error("[Duels] Couldn't read {}, using defaults", file, e);
            defaults = new TournamentSettings();
        }
    }

    public static void setDefaults(TournamentSettings settings) {
        defaults = settings.copy().normalize();
        save();
    }

    private static void save() {
        Path file = file();
        try {
            Files.createDirectories(file.getParent());
            try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
                TournamentStore.GSON.toJson(defaults, writer);
            }
        } catch (IOException e) {
            DuelsLdMod.LOGGER.error("[Duels] Couldn't write {}", file, e);
        }
    }
}
