package dev.neoboost;

/**
 * Frame-rate governor: picks a quality level from one-second frame windows.
 * Level 0 is the player's own settings; each level above trades a little more quality for speed.
 * Drops fast (two bad seconds), climbs back slowly, and backs off when a climb cannot be held.
 * No Minecraft types here so the logic can be simulated outside the game.
 */
final class Governor {
    static final long SEC = 1_000_000_000L;
    static final long STEP_COOLDOWN = 3 * SEC;
    static final long MIN_RAISE_DELAY = 30 * SEC;
    static final long MAX_RAISE_DELAY = 300 * SEC;
    static final long PROBE = 12 * SEC;
    /** Chunk loading right after a climb causes short hitches; judge only the average during this grace. */
    static final long RAISE_HITCH_GRACE = 4 * SEC;
    static final int HITCHES_PER_WINDOW = 3;
    /** The retained-heap estimate lags by its sample window; wait this long between memory-driven steps. */
    static final long MEM_COOLDOWN = 20 * SEC;

    int level;
    int maxLevel;
    private int badStreak;
    private long lastChange;
    private long lastRaise;
    private long goodSince;
    private long raiseDelay;
    private long probeEnd;

    Governor() {
        reset();
    }

    void reset() {
        level = 0;
        badStreak = 0;
        lastChange = Long.MIN_VALUE / 2;
        lastRaise = Long.MIN_VALUE / 2;
        goodSince = -1;
        raiseDelay = MIN_RAISE_DELAY;
        probeEnd = -1;
    }

    /**
     * @param fps        average frame rate over the window
     * @param hitches    frames in the window longer than 2.5 target frame times
     * @param memHigh    retained heap is near the limit: shed load like a slow frame
     * @param memHold    retained heap is high: do not climb
     * @return the level to apply
     */
    int evaluate(double fps, int hitches, int target, boolean memHigh, boolean memHold, long now) {
        boolean hitchy = hitches >= HITCHES_PER_WINDOW && now - lastRaise >= RAISE_HITCH_GRACE;
        boolean bad = (memHigh && now - lastChange >= MEM_COOLDOWN) || fps < target * 0.95 || hitchy;
        if (bad) {
            goodSince = -1;
            if (probeEnd >= 0) {
                // The last climb could not be held: go back and wait longer before the next try.
                probeEnd = -1;
                badStreak = 0;
                raiseDelay = Math.min(raiseDelay * 2, MAX_RAISE_DELAY);
                return step(1, now);
            }
            if (++badStreak >= 2 && now - lastChange >= STEP_COOLDOWN) {
                badStreak = 0;
                return step(1, now);
            }
            return level;
        }
        badStreak = 0;
        if (goodSince < 0) goodSince = now;
        if (probeEnd >= 0 && now >= probeEnd) {
            probeEnd = -1;
            raiseDelay = Math.max(MIN_RAISE_DELAY, raiseDelay * 3 / 4);
        }
        if (probeEnd < 0 && level > 0 && !memHold
                && now - goodSince >= raiseDelay && now - lastChange >= raiseDelay) {
            probeEnd = now + PROBE;
            goodSince = now;
            lastRaise = now;
            return step(-1, now);
        }
        return level;
    }

    private int step(int delta, long now) {
        int next = Math.clamp(level + delta, 0, maxLevel);
        if (next != level) {
            level = next;
            lastChange = now;
        }
        return level;
    }
}
