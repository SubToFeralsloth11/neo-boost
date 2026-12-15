package dev.neoboost;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;

import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.InactivityFpsLimit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class NeoBoost implements ClientModInitializer {
    static final Logger LOG = LoggerFactory.getLogger("neoboost");
    /** Video options framerateLimit uses this value for "Unlimited". */
    private static final int UNLIMITED_FPS = 260;
    private static final int TUNED_SIMULATION_DISTANCE = 8;
    private static final long JOIN_SETTLE = 15 * Governor.SEC;
    private static final long DIMENSION_SETTLE = 8 * Governor.SEC;
    private static final double MEM_HIGH = 0.85;
    private static final double MEM_HOLD = 0.70;

    private static Config config;
    private static final Governor governor = new Governor();
    /** Player's own settings while the governor manages them; null at level 0. */
    private static Snapshot baseline;
    /** What the governor last wrote to the options; used to spot changes the player makes. */
    private static Snapshot applied;

    // Frame window, render thread only.
    private static long windowStart;
    private static long lastFrame;
    private static int frames;
    private static int hitches;
    private static long settleUntil;
    private static double lastFps;
    private static ClientLevel seenLevel;

    // Retained heap estimate: the lowest heap use over the last samples approximates the live set.
    private static final long[] heapSamples = new long[15];
    private static int heapIndex;
    private static int heapCount;

    @Override
    public void onInitializeClient() {
        config = Config.load(FabricLoader.getInstance().getConfigDir().resolve("neoboost.json"));
        ClientLifecycleEvents.CLIENT_STARTED.register(NeoBoost::onStarted);
        ClientLifecycleEvents.CLIENT_STOPPING.register(mc -> resetGovernor(mc.options));
        ClientTickEvents.END_CLIENT_TICK.register(NeoBoost::onTick);
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, context) -> dispatcher.register(literal("neoboost")
                .executes(NeoBoost::status)
                .then(literal("on").executes(c -> setEnabled(c, true)))
                .then(literal("off").executes(c -> setEnabled(c, false)))
                .then(literal("target").then(argument("fps", IntegerArgumentType.integer(30, 240)).executes(c -> {
                    config.targetFps = IntegerArgumentType.getInteger(c, "fps");
                    config.save();
                    return feedback(c, "Target set to " + config.targetFps + " FPS");
                })))
                .then(literal("minview").then(argument("chunks", IntegerArgumentType.integer(2, 32)).executes(c -> {
                    config.minRenderDistance = IntegerArgumentType.getInteger(c, "chunks");
                    config.save();
                    resetGovernor(Minecraft.getInstance().options);
                    return feedback(c, "Lowest view distance set to " + config.minRenderDistance + " chunks");
                })))
                .then(literal("messages").then(argument("show", BoolArgumentType.bool()).executes(c -> {
                    config.messages = BoolArgumentType.getBool(c, "show");
                    config.save();
                    return feedback(c, "Messages " + (config.messages ? "on" : "off"));
                })))));
    }

    private static void onStarted(Minecraft mc) {
        Options o = mc.options;
        if (config.savedBaseline != null) {
            // Last session ended without restoring (crash or kill): put the player's settings back.
            config.savedBaseline.applyTo(o);
            config.savedBaseline = null;
            o.save();
            config.save();
            LOG.info("Restored video settings saved before the last session ended");
        }
        if (!config.tuned) {
            if (o.simulationDistance().get() > TUNED_SIMULATION_DISTANCE) o.simulationDistance().set(TUNED_SIMULATION_DISTANCE);
            o.inactivityFpsLimit().set(InactivityFpsLimit.AFK);
            if (!o.enableVsync().get() && o.framerateLimit().get() > config.targetFps) o.framerateLimit().set(config.targetFps);
            o.save();
            config.tuned = true;
            config.save();
            LOG.info("Applied one-time tuning");
        }
    }

    /** Called at the start of every frame on the render thread. */
    public static void onFrame(long now) {
        Minecraft mc = Minecraft.getInstance();
        if (!config.enabled || now < settleUntil || mc.level == null || mc.player == null || GuiState.screenOpen(mc)
                || GuiState.overlayOpen(mc) || mc.isPaused() || !mc.isWindowActive()) {
            windowStart = 0;
            return;
        }
        if (windowStart == 0) {
            windowStart = lastFrame = now;
            frames = hitches = 0;
            return;
        }
        int target = effectiveTarget(mc.options);
        if (now - lastFrame > Governor.SEC * 5 / (2L * target)) hitches++;
        lastFrame = now;
        frames++;
        long span = now - windowStart;
        if (span < Governor.SEC) return;
        lastFps = frames * (double) Governor.SEC / span;
        evaluate(mc.options, lastFps, hitches, target, now);
        windowStart = now;
        frames = hitches = 0;
    }

    private static void evaluate(Options o, double fps, int frameHitches, int target, long now) {
        double heap = sampleHeap();
        if (baseline == null) governor.maxLevel = Snapshot.maxLevel(Snapshot.capture(o), config);
        int before = governor.level;
        int after = governor.evaluate(fps, frameHitches, target, heap > MEM_HIGH, heap > MEM_HOLD, now);
        if (after == before) return;
        if (baseline == null) {
            baseline = Snapshot.capture(o);
            config.savedBaseline = baseline;
            config.save();
        }
        int renderBefore = o.renderDistance().get();
        if (after == 0) {
            // Keep the governor's probe and back-off state: a climb back to level 0 is still on trial.
            restoreBaseline(o);
        } else {
            Snapshot.forLevel(baseline, after, config).applyTo(o);
            applied = Snapshot.capture(o);
        }
        LOG.debug("Level {} -> {} at {} FPS, {} hitches, heap {}", before, after, (int) fps, frameHitches, heap);
        int renderAfter = o.renderDistance().get();
        Minecraft mc = Minecraft.getInstance();
        if (config.messages && mc.player != null && renderAfter != renderBefore) {
            mc.player.sendOverlayMessage(Component.literal("Neo Boost: view distance " + renderBefore + " \u2192 " + renderAfter));
        }
    }

    private static int effectiveTarget(Options o) {
        int limit = o.framerateLimit().get();
        return limit < UNLIMITED_FPS ? Math.min(config.targetFps, limit) : config.targetFps;
    }

    private static double sampleHeap() {
        Runtime rt = Runtime.getRuntime();
        heapSamples[heapIndex] = rt.totalMemory() - rt.freeMemory();
        heapIndex = (heapIndex + 1) % heapSamples.length;
        heapCount = Math.min(heapCount + 1, heapSamples.length);
        long min = Long.MAX_VALUE;
        for (int i = 0; i < heapCount; i++) min = Math.min(min, heapSamples[i]);
        return min / (double) rt.maxMemory();
    }

    private static void onTick(Minecraft mc) {
        ClientLevel level = mc.level;
        if (level != seenLevel) {
            long now = System.nanoTime();
            if (level == null) {
                // Left the world: hand the player's settings back and return freed memory to macOS.
                resetGovernor(mc.options);
                heapCount = 0;
                Thread.ofVirtual().start(System::gc);
            } else {
                settleUntil = now + (seenLevel == null ? JOIN_SETTLE : DIMENSION_SETTLE);
            }
            seenLevel = level;
        }
        if (applied != null && !GuiState.screenOpen(mc)) {
            Snapshot current = Snapshot.capture(mc.options);
            if (!current.equals(applied)) {
                // The player changed a setting themselves: that becomes their new choice.
                baseline = baseline.withUserChanges(applied, current);
                resetGovernor(mc.options);
            }
        }
    }

    /** Puts the player's own settings back and forgets the governor's state. */
    private static void resetGovernor(Options o) {
        governor.reset();
        restoreBaseline(o);
        windowStart = 0;
    }

    private static void restoreBaseline(Options o) {
        if (baseline == null) return;
        baseline.applyTo(o);
        o.save();
        baseline = null;
        applied = null;
        config.savedBaseline = null;
        config.save();
    }

    private static int setEnabled(CommandContext<FabricClientCommandSource> c, boolean on) {
        config.enabled = on;
        config.save();
        if (!on) resetGovernor(Minecraft.getInstance().options);
        return feedback(c, "Governor " + (on ? "on" : "off"));
    }

    private static int status(CommandContext<FabricClientCommandSource> c) {
        Options o = Minecraft.getInstance().options;
        Runtime rt = Runtime.getRuntime();
        long mb = 1024 * 1024;
        String base = baseline == null ? "your settings" : "lowered from " + baseline.render() + " chunks";
        c.getSource().sendFeedback(Component.literal("Neo Boost " + (config.enabled ? "on" : "off")
                + " | target " + effectiveTarget(o) + " FPS | last " + Math.round(lastFps) + " FPS"
                + "\nLevel " + governor.level + "/" + governor.maxLevel + " | view " + o.renderDistance().get()
                + " chunks (" + base + ") | simulation " + o.simulationDistance().get()
                + "\nHeap " + (rt.totalMemory() - rt.freeMemory()) / mb + " / " + rt.maxMemory() / mb + " MB"));
        return 1;
    }

    private static int feedback(CommandContext<FabricClientCommandSource> c, String text) {
        c.getSource().sendFeedback(Component.literal("Neo Boost: " + text));
        return 1;
    }
}
