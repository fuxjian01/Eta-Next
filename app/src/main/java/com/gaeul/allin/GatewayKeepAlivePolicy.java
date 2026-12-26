package com.gaeul.allin;

import com.gaeul.allin.json.JSONArray;
import com.gaeul.allin.json.JSONObject;

/**
 * Pure-JVM policy engine for local gateway keep-alive diagnostics, freeze detection,
 * and non-intrusive permission upgrade prompts.
 */
final class GatewayKeepAlivePolicy {
    static final long STEADY_PROBE_INTERVAL_MS = 45_000L;
    static final long LOCK_IDLE_GRACE_MS = 10_000L;
    static final long LOCK_SAFETY_TIMEOUT_MS = 10L * 60_000L;
    static final long FREEZE_GAP_THRESHOLD_MS = 180_000L;
    static final long MAX_PLAUSIBLE_GAP_MS = 24L * 3600_000L;
    static final long PROMPT_COOLDOWN_MS = 24L * 3600_000L;
    static final int PROMPT_WORSENING_DELTA = 2;

    private GatewayKeepAlivePolicy() {}

    static final class HeartbeatEvaluation {
        final boolean freezeDetected;
        final long gapSeconds;

        HeartbeatEvaluation(boolean freezeDetected, long gapSeconds) {
            this.freezeDetected = freezeDetected;
            this.gapSeconds = gapSeconds;
        }
    }

    /**
     * Detects whether a live service missed scheduling beyond expected periodic cadence.
     * The caller uses monotonic uptime so device deep sleep does not count as a missed heartbeat.
     */
    static HeartbeatEvaluation evaluateHeartbeatGap(
            boolean enabled, boolean foreground, long previousElapsedMs, long nowElapsedMs,
            long expectedIntervalMs) {
        if (!enabled || !foreground || previousElapsedMs <= 0L || nowElapsedMs <= previousElapsedMs) {
            return new HeartbeatEvaluation(false, 0L);
        }
        long deltaMs = nowElapsedMs - previousElapsedMs;
        long thresholdMs = Math.max(FREEZE_GAP_THRESHOLD_MS, expectedIntervalMs * 3L);
        if (deltaMs >= thresholdMs && deltaMs <= MAX_PLAUSIBLE_GAP_MS) {
            return new HeartbeatEvaluation(true, deltaMs / 1000L);
        }
        return new HeartbeatEvaluation(false, deltaMs / 1000L);
    }

    static final class Snapshot {
        boolean gatewayEnabled = true;
        boolean serviceRunning = true;
        boolean foregroundStarted = true;
        boolean notificationsKnown;
        boolean notificationsOk = true;
        boolean channelBlocked;
        boolean batteryKnown;
        boolean batteryIgnored = true;
        boolean backgroundRestrictedKnown;
        boolean backgroundRestricted;
        boolean dataSaverKnown;
        boolean dataSaverRestricted;
        boolean powerSaveActive;
        boolean audioEnabled;
        boolean audioPlaying;
        boolean accessibilityEnabled;
        boolean accessibilityRunning;
        boolean startRestricted;
        boolean foregroundStartFailed;
        int suspectedFreezeCount;
        int startRestrictedCount;
        int externalUnfreezeCount;
        long lastFreezeAt;
        long lastFreezeGapSeconds;
        long dismissedAt;
        int dismissedEventCount;
        long now;
    }

    static Snapshot snapshotFrom(
            JSONObject permissions, JSONObject health, JSONObject watchdog,
            JSONObject freezeStats, long now) {
        Snapshot s = new Snapshot();
        s.now = now;
        JSONObject p = permissions == null ? new JSONObject() : permissions;
        JSONObject noti = p.optJSONObject("notifications");
        if (noti != null) {
            s.notificationsKnown = noti.optBoolean("known", false);
            s.notificationsOk = !s.notificationsKnown || noti.optBoolean("ok", false);
            s.channelBlocked = noti.optBoolean("channelBlocked", false);
            if (s.channelBlocked) s.notificationsOk = false;
        }
        JSONObject batt = p.optJSONObject("battery");
        if (batt != null) {
            s.batteryKnown = batt.optBoolean("known", false);
            s.batteryIgnored = !s.batteryKnown || batt.optBoolean("ignored", false);
        }
        JSONObject bg = p.optJSONObject("backgroundRestricted");
        if (bg != null) {
            s.backgroundRestrictedKnown = bg.optBoolean("known", false);
            s.backgroundRestricted = s.backgroundRestrictedKnown && bg.optBoolean("restricted", false);
        }
        JSONObject ds = p.optJSONObject("dataSaver");
        if (ds != null) {
            s.dataSaverKnown = ds.optBoolean("known", false);
            s.dataSaverRestricted = s.dataSaverKnown && ds.optBoolean("restricted", false);
        }
        JSONObject ps = p.optJSONObject("powerSave");
        if (ps != null) {
            s.powerSaveActive = ps.optBoolean("active", false);
        }
        JSONObject ka = p.optJSONObject("backgroundKeepAlive");
        if (ka != null) {
            s.audioEnabled = ka.optBoolean("audioEnabled", false);
            s.audioPlaying = ka.optBoolean("audioPlaying", false);
        }
        JSONObject acc = p.optJSONObject("accessibility");
        if (acc != null) {
            s.accessibilityEnabled = acc.optBoolean("enabled", false);
            s.accessibilityRunning = acc.optBoolean("running", false);
        }
        if (health != null) {
            s.gatewayEnabled = health.optBoolean("enabled", true);
            s.foregroundStarted = health.optBoolean("foreground", true);
            String ph = health.optString("phase", "");
            String err = health.optString("errorType", "");
            s.foregroundStartFailed = "foregroundStartFailed".equals(ph) || err.contains("ForegroundService");
            s.startRestricted = "startRestricted".equals(ph) || !health.optString("foregroundStartError", "").isEmpty();
            s.serviceRunning = health.optBoolean("listenerAlive", true) || "healthy".equals(ph);
        }
        if (watchdog != null && watchdog.optBoolean("reportedTargetMatches", false)) {
            s.externalUnfreezeCount = Math.max(0, watchdog.optInt("unfreezeCount", 0));
        }
        if (freezeStats != null) {
            s.suspectedFreezeCount = Math.max(0, freezeStats.optInt("suspectedCount", 0));
            s.startRestrictedCount = Math.max(0, freezeStats.optInt("startRestrictedCount", 0));
            s.lastFreezeAt = Math.max(0L, freezeStats.optLong("lastFreezeAt", 0L));
            s.lastFreezeGapSeconds = Math.max(0L, freezeStats.optLong("lastFreezeGapSeconds", 0L));
            s.dismissedAt = Math.max(0L, freezeStats.optLong("dismissedAt", 0L));
            s.dismissedEventCount = Math.max(0, freezeStats.optInt("dismissedEventCount", 0));
        }
        return s;
    }

    static JSONObject evaluateUpgradePrompt(Snapshot s) {
        // 1.7.4 用户定版：保活提示全删（后台限制/通知权限/电池白名单/MediaSession），
        // 内嵌同进程不单独保活，永不弹窗。
        JSONObject out = new JSONObject();
        out.put("shouldPrompt", false);
        out.put("severity", "none");
        out.put("missingItems", new JSONArray());
        out.put("reasons", new JSONArray());
        return out;
    }

    private static String formatDuration(long sec) {
        if (sec < 60L) return sec + " 秒";
        if (sec < 3600L) return Math.max(1L, sec / 60L) + " 分钟";
        return (sec / 3600L) + " 小时";
    }
}
