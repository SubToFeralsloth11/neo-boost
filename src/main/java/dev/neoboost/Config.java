package dev.neoboost;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** config/neoboost.json */
final class Config {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    boolean enabled = true;
    int targetFps = 60;
    int minRenderDistance = 6;
    int minSimulationDistance = 5;
    boolean messages = false;
    /** One-time machine tuning has run. */
    boolean tuned = false;
    /** The player's own settings while the governor has lowered them; restored on exit or after a crash. */
    Snapshot savedBaseline;

    private transient Path path;

    static Config load(Path path) {
        Config config = null;
        if (Files.exists(path)) {
            try {
                config = GSON.fromJson(Files.readString(path), Config.class);
            } catch (IOException | RuntimeException e) {
                NeoBoost.LOG.warn("Unreadable {}, using defaults", path, e);
            }
        }
        if (config == null) config = new Config();
        config.path = path;
        config.targetFps = Math.clamp(config.targetFps, 30, 240);
        config.minRenderDistance = Math.clamp(config.minRenderDistance, 2, 32);
        config.minSimulationDistance = Math.clamp(config.minSimulationDistance, 5, 32);
        return config;
    }

    void save() {
        try {
            Files.createDirectories(path.getParent());
            Files.writeString(path, GSON.toJson(this));
        } catch (IOException e) {
            NeoBoost.LOG.warn("Could not save {}", path, e);
        }
    }
}
