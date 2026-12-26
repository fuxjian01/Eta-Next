package io.github.mangi.eta.agent.virtualdisplay

/**
 * 会话结束后虚拟屏保留时长的纯计算：保留截止点 = 会话结束时刻 + 设定分钟数。
 * 设置在保留期间被改动时按同一结束时刻重算剩余时长，改小到已超时则立即关闭，
 * 改大则顺延，不重新从改动时刻起算一整段。
 */
internal object VirtualDisplayRetentionPolicy {

    /** 距自动关闭还剩多少毫秒；0 表示现在就该关（含设定 0 分钟）。 */
    fun remainingMs(sessionEndedAtElapsedMs: Long, nowElapsedMs: Long, keepMinutes: Int): Long {
        if (keepMinutes <= 0) return 0L
        val deadlineMs = sessionEndedAtElapsedMs + keepMinutes * 60_000L
        return (deadlineMs - nowElapsedMs).coerceAtLeast(0L)
    }
}
