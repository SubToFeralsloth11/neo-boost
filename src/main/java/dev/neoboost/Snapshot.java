package dev.neoboost;

import net.minecraft.client.CloudStatus;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.server.level.ParticleStatus;

/** The video settings the governor manages. */
record Snapshot(int render, int simulation, ParticleStatus particles, CloudStatus clouds, int weather) {
    static final int WEATHER_REDUCED = 5;

    static Snapshot capture(Options o) {
        return new Snapshot(o.renderDistance().get(), o.simulationDistance().get(), o.particles().get(),
                o.cloudStatus().get(), o.weatherRadius().get());
    }

    void applyTo(Options o) {
        set(o.renderDistance(), render);
        set(o.simulationDistance(), simulation);
        set(o.particles(), particles);
        set(o.cloudStatus(), clouds);
        set(o.weatherRadius(), weather);
    }

    private static <T> void set(OptionInstance<T> option, T value) {
        if (!option.get().equals(value)) option.set(value);
    }

    /** Lowest render distance the governor will go to; never above the player's own choice. */
    static int floor(Snapshot base, Config config) {
        return Math.min(base.render, config.minRenderDistance);
    }

    /** Level 1 sheds effects, each further level drops one chunk of view, the last also minimises particles. */
    static int maxLevel(Snapshot base, Config config) {
        return 2 + base.render - floor(base, config);
    }

    static Snapshot forLevel(Snapshot base, int level, Config config) {
        if (level <= 0) return base;
        int render = Math.max(floor(base, config), base.render - (level - 1));
        int simulation = Math.min(base.simulation, Math.max(config.minSimulationDistance, render));
        ParticleStatus particles = level >= maxLevel(base, config) ? ParticleStatus.MINIMAL
                : base.particles.ordinal() >= ParticleStatus.DECREASED.ordinal() ? base.particles : ParticleStatus.DECREASED;
        return new Snapshot(render, simulation, particles, CloudStatus.OFF, Math.min(base.weather, WEATHER_REDUCED));
    }

    /** Takes the player's value for every setting they changed away from what the governor last applied. */
    Snapshot withUserChanges(Snapshot applied, Snapshot current) {
        return new Snapshot(
                current.render != applied.render ? current.render : render,
                current.simulation != applied.simulation ? current.simulation : simulation,
                current.particles != applied.particles ? current.particles : particles,
                current.clouds != applied.clouds ? current.clouds : clouds,
                current.weather != applied.weather ? current.weather : weather);
    }
}
