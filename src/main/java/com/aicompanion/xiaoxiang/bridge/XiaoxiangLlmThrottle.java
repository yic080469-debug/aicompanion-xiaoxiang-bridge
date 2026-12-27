package com.aicompanion.xiaoxiang.bridge;

import com.aicompanion.entity.CompanionAgent;
import com.aicompanion.llm.AiActionCommand;
import com.aicompanion.xiaoxiang.AiCompanionXiaoxiangMod;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Coordinates outgoing LLM HTTP requests across multiple AI companions sharing one API key:
 * <ul>
 *   <li><b>Async request pacing</b>: staggers concurrent HTTP requests by at least 1.5s on worker threads
 *       (never blocking the server tick thread) so 2–12 companions never burst-collide on RPM/concurrency limits.</li>
 *   <li><b>429 / 503 adaptive backoff</b>: pauses autonomous background turns for 65s (escalating to 120s on
 *       consecutive 429s) so provider 1-minute RPM sliding windows recover cleanly instead of hammering 429 every 10s.</li>
 *   <li><b>Cultivation task protection</b>: suppresses autonomous background LLM polling while a companion is
 *       actively meditating on a cushion, undergoing tribulation, or tending alchemy/refining/farming/sect tasks.</li>
 *   <li><b>Global autonomous pacing</b>: caps autonomous background LLM turns to at most 1 every 22s across all
 *       companions combined (~2.7 RPM), reserving headroom for direct player chat.</li>
 * </ul>
 */
public final class XiaoxiangLlmThrottle {
    private static final long MIN_HTTP_GAP_MS = 1500L;
    private static final long GLOBAL_AUTONOMOUS_GAP_MS = 22_000L;
    private static final long BANTER_GAP_MS = 35_000L;
    private static final long BACKOFF_FIRST_MS = 65_000L;
    private static final long BACKOFF_MAX_MS = 120_000L;

    private static final Object PACE_LOCK = new Object();
    private static long nextAllowedHttpMs = 0L;

    private static final AtomicLong BACKOFF_UNTIL_MS = new AtomicLong(0L);
    private static final AtomicInteger CONSECUTIVE_429 = new AtomicInteger(0);
    private static final AtomicLong LAST_AUTONOMOUS_MS = new AtomicLong(0L);
    private static final AtomicLong LAST_BANTER_MS = new AtomicLong(0L);

    private XiaoxiangLlmThrottle() {
    }

    public static void recordRateLimit(int statusCode) {
        if (statusCode != 429 && statusCode != 503) {
            return;
        }
        int streak = CONSECUTIVE_429.incrementAndGet();
        long waitMs = streak <= 1 ? BACKOFF_FIRST_MS : BACKOFF_MAX_MS;
        long now = System.currentTimeMillis();
        BACKOFF_UNTIL_MS.accumulateAndGet(now + waitMs, Math::max);
        AiCompanionXiaoxiangMod.LOGGER.info(
                "[AI Companion x Xiaoxiang] LLM HTTP {} detected (streak={}); pausing autonomous polling for {}s to let RPM recover.",
                statusCode, streak, waitMs / 1000L);
    }

    public static void recordSuccess() {
        CONSECUTIVE_429.set(0);
        BACKOFF_UNTIL_MS.set(0L);
    }

    public static boolean isInRateLimitBackoff() {
        return System.currentTimeMillis() < BACKOFF_UNTIL_MS.get();
    }

    public static long remainingBackoffSeconds() {
        long rem = BACKOFF_UNTIL_MS.get() - System.currentTimeMillis();
        return rem > 0L ? (rem + 999L) / 1000L : 0L;
    }

    /**
     * Called on async HTTP worker threads right before building/sending a request so concurrent companions
     * (e.g. startup testConnection or multi-companion broadcast) stagger cleanly by >= 1.5s without blocking server ticks.
     */
    public static void paceOutgoingHttpRequest() {
        long sleepMs;
        synchronized (PACE_LOCK) {
            long now = System.currentTimeMillis();
            long scheduled = Math.max(now, nextAllowedHttpMs);
            nextAllowedHttpMs = scheduled + MIN_HTTP_GAP_MS;
            sleepMs = scheduled - now;
        }
        if (sleepMs > 0L && sleepMs <= 12_000L) {
            try {
                Thread.sleep(sleepMs);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Decides whether an autonomous background turn should be skipped right now.
     * Direct human player messages ({@code autonomous == false}) are NEVER blocked.
     */
    public static boolean shouldSuppressAutonomousTurn(CompanionAgent companion, boolean autonomous) {
        if (!autonomous) {
            return false;
        }
        long now = System.currentTimeMillis();
        // 1. Respect 429 RPM recovery window
        if (now < BACKOFF_UNTIL_MS.get()) {
            return true;
        }
        // 2. Do not interrupt ongoing sustained cultivation tasks (meditating, tribulation, alchemy/refining, farming, sect task)
        if (isDoingSustainedCultivationTask(companion)) {
            return true;
        }
        // 3. Global multi-companion autonomous pacing (~2.7 RPM max across all companions)
        while (true) {
            long last = LAST_AUTONOMOUS_MS.get();
            if (now - last < GLOBAL_AUTONOMOUS_GAP_MS) {
                return true;
            }
            if (LAST_AUTONOMOUS_MS.compareAndSet(last, now)) {
                return false;
            }
        }
    }

    public static boolean shouldSuppressBanter() {
        long now = System.currentTimeMillis();
        if (now < BACKOFF_UNTIL_MS.get()) {
            return true;
        }
        while (true) {
            long last = LAST_BANTER_MS.get();
            if (now - last < BANTER_GAP_MS) {
                return true;
            }
            if (LAST_BANTER_MS.compareAndSet(last, now)) {
                return false;
            }
        }
    }

    public static boolean isDoingSustainedCultivationTask(CompanionAgent companion) {
        if (companion == null) {
            return false;
        }
        AiActionCommand cmd = companion.action();
        if (cmd == null || cmd.type() != AiActionCommand.ActionType.INTERACT_BLOCK || cmd.target() == null) {
            return false;
        }
        String t = cmd.target().strip().toLowerCase(Locale.ROOT);
        if (!t.startsWith("xx:")) {
            return false;
        }
        return (t.startsWith("xx:meditate") && !t.contains("stop"))
                || t.startsWith("xx:breakthrough")
                || t.startsWith("xx:tribulation")
                || t.startsWith("xx:refine")
                || t.startsWith("xx:alchemy")
                || t.startsWith("xx:forge")
                || t.startsWith("xx:refining")
                || t.startsWith("xx:farm")
                || t.startsWith("xx:sect_task")
                || t.startsWith("xx:secttask");
    }

    /**
     * Detects internal autonomous-play prompts so offline fallback never mis-matches words like "回家"
     * inside system instructions and aborts an active meditation/furnace task.
     */
    public static boolean isInternalAutonomousPrompt(String input) {
        if (input == null || input.isBlank()) {
            return false;
        }
        String low = input.toLowerCase(Locale.ROOT);
        return low.contains("autonomous play turn")
                || low.contains("autonomous cultivation turn")
                || low.contains("independent minecraft co-op player")
                || low.contains("自主游玩")
                || low.contains("自主修仙回合")
                || low.contains("自主行动")
                || low.contains("独立联机")
                || low.contains("replytext")
                || low.contains("mine_block")
                || low.contains("砍6棵原木")
                || low.contains("不要一直")
                || (input.length() > 90 && (low.contains("回家") || low.contains("基地") || low.contains("木镐")));
    }
}
