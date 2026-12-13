package net.ledok.duels_ld.tournament;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import net.ledok.duels_ld.DuelsLdMod;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * Tournaments as JSON files, one per tournament: {@code <world>/data/duels_ld/tournaments/<id>.json}.
 *
 * <p>Written right after every change (not at the next world save), through a temp file and an atomic move, so a
 * crash loses at most the change in flight and never leaves half a file. Readable for staff on purpose.
 */
public final class TournamentStore {
    static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private final Path dir;

    public TournamentStore(Path dir) {
        this.dir = dir;
    }

    public List<Tournament> loadAll() {
        List<Tournament> out = new ArrayList<>();
        if (!Files.isDirectory(dir)) return out;
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, "*.json")) {
            for (Path file : files) {
                try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                    Tournament t = GSON.fromJson(reader, Tournament.class);
                    if (t != null && t.id != null) {
                        if (t.settings == null) t.settings = new TournamentSettings();
                        // Saves from before 1.13.0 have no reminder list.
                        if (t.remindersSent == null) t.remindersSent = new ArrayList<>();
                        if (t.mailed == null) t.mailed = new ArrayList<>();
                        if (t.banned == null) t.banned = new ArrayList<>();
                        if (t.kickNotices == null) t.kickNotices = new ArrayList<>();
                        if (t.rentedArenas == null) t.rentedArenas = new ArrayList<>();
                        t.settings.normalize();
                        out.add(t);
                    }
                } catch (IOException | JsonParseException e) {
                    DuelsLdMod.LOGGER.error("[Duels] Couldn't read tournament file {}", file, e);
                }
            }
        } catch (IOException e) {
            DuelsLdMod.LOGGER.error("[Duels] Couldn't list {}", dir, e);
        }
        return out;
    }

    public void save(Tournament t) {
        try {
            Files.createDirectories(dir);
            Path file = dir.resolve(t.id + ".json");
            Path tmp = dir.resolve(t.id + ".json.tmp");
            try (Writer writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                GSON.toJson(t, writer);
            }
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            DuelsLdMod.LOGGER.error("[Duels] Couldn't save tournament {}", t.id, e);
        }
    }
}
