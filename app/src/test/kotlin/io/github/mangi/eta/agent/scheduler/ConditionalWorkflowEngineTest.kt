package io.github.mangi.eta.agent.scheduler

import io.github.mangi.eta.data.model.ScheduledTask
import io.github.mangi.eta.data.model.ScheduledTaskQuietHours
import io.github.mangi.eta.data.model.ScheduledTaskSchedule
import io.github.mangi.eta.data.model.ScheduledTaskTriggerKind
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ConditionalWorkflowEngineTest {
    private val shanghai: ZoneId = ZoneId.of("Asia/Shanghai")
    private val ownPackage = "io.github.mangi.eta"
    private val noonMs: Long =
        ZonedDateTime.of(2026, 12, 17, 12, 0, 0, 0, shanghai).toInstant().toEpochMilli()

    private fun task(
        kind: ScheduledTaskTriggerKind,
        enabled: Boolean = true,
        schedule: ScheduledTaskSchedule = ScheduledTaskSchedule(kind = kind),
        quietHours: ScheduledTaskQuietHours = ScheduledTaskQuietHours(),
    ): ScheduledTask = ScheduledTask(
        id = "task-1",
        name = "工作流",
        prompt = "做点事",
        enabled = enabled,
        schedule = schedule.copy(kind = kind, isConditionalWorkflow = true),
        quietHours = quietHours,
    )

    private fun evaluate(
        task: ScheduledTask,
        event: ConditionalWorkflowEngine.Event,
        nowMs: Long = noonMs,
        lastFiredAtMs: Long? = null,
    ): ConditionalWorkflowEngine.Decision = ConditionalWorkflowEngine.evaluate(
        task = task,
        event = event,
        nowMs = nowMs,
        lastFiredAtMs = lastFiredAtMs,
        ownPackageName = ownPackage,
        zone = shanghai,
    )

    @Test
    fun chargingConnectedFiresOnlyMatchingKind() {
        val connected = task(ScheduledTaskTriggerKind.CHARGING_CONNECTED)
        assertEquals(
            ConditionalWorkflowEngine.Decision.Fire,
            evaluate(connected, ConditionalWorkflowEngine.Event.ChargingConnected),
        )
        assertEquals(
            ConditionalWorkflowEngine.Decision.Skip(ConditionalWorkflowEngine.SkipReason.KIND_MISMATCH),
            evaluate(connected, ConditionalWorkflowEngine.Event.ChargingDisconnected),
        )
    }

    @Test
    fun disabledAndTimeTasksNeverFireOnEvents() {
        assertEquals(
            ConditionalWorkflowEngine.Decision.Skip(ConditionalWorkflowEngine.SkipReason.DISABLED),
            evaluate(
                task(ScheduledTaskTriggerKind.CHARGING_CONNECTED, enabled = false),
                ConditionalWorkflowEngine.Event.ChargingConnected,
            ),
        )
        assertEquals(
            ConditionalWorkflowEngine.Decision.Skip(ConditionalWorkflowEngine.SkipReason.NOT_EVENT_TASK),
            evaluate(
                task(ScheduledTaskTriggerKind.DAILY),
                ConditionalWorkflowEngine.Event.ChargingConnected,
            ),
        )
    }

    @Test
    fun cooldownBlocksRepeatWithinWindow() {
        val charging = task(
            ScheduledTaskTriggerKind.CHARGING_CONNECTED,
            schedule = ScheduledTaskSchedule(cooldownMinutes = 30),
        )
        val event = ConditionalWorkflowEngine.Event.ChargingConnected
        assertEquals(
            ConditionalWorkflowEngine.Decision.Skip(ConditionalWorkflowEngine.SkipReason.COOLDOWN),
            evaluate(charging, event, lastFiredAtMs = noonMs - 29 * 60_000L),
        )
        assertEquals(
            ConditionalWorkflowEngine.Decision.Fire,
            evaluate(charging, event, lastFiredAtMs = noonMs - 30 * 60_000L),
        )
    }

    @Test
    fun quietHoursSkipEvent() {
        val charging = task(
            ScheduledTaskTriggerKind.CHARGING_DISCONNECTED,
            quietHours = ScheduledTaskQuietHours(
                enabled = true,
                startHour = 23,
                startMinute = 0,
                endHour = 7,
                endMinute = 30,
            ),
        )
        val nightMs =
            ZonedDateTime.of(2026, 12, 17, 23, 30, 0, 0, shanghai).toInstant().toEpochMilli()
        assertEquals(
            ConditionalWorkflowEngine.Decision.Skip(ConditionalWorkflowEngine.SkipReason.QUIET_HOURS),
            evaluate(
                charging,
                ConditionalWorkflowEngine.Event.ChargingDisconnected,
                nowMs = nightMs,
            ),
        )
    }

    @Test
    fun notificationMatchesPackageAndKeyword() {
        val workflow = task(
            ScheduledTaskTriggerKind.NOTIFICATION,
            schedule = ScheduledTaskSchedule(
                notificationPackage = "com.tencent.mm",
                notificationKeyword = "验证码",
            ),
        )
        fun posted(
            pkg: String = "com.tencent.mm",
            title: String? = "微信",
            text: String? = "您的验证码是 123456",
            isOngoing: Boolean = false,
            isGroupSummary: Boolean = false,
        ) = ConditionalWorkflowEngine.Event.NotificationPosted(
            packageName = pkg,
            title = title,
            text = text,
            subText = null,
            isOngoing = isOngoing,
            isGroupSummary = isGroupSummary,
        )

        assertEquals(ConditionalWorkflowEngine.Decision.Fire, evaluate(workflow, posted()))
        assertEquals(
            ConditionalWorkflowEngine.Decision.Skip(ConditionalWorkflowEngine.SkipReason.PACKAGE_MISMATCH),
            evaluate(workflow, posted(pkg = "com.example.other")),
        )
        assertEquals(
            ConditionalWorkflowEngine.Decision.Skip(ConditionalWorkflowEngine.SkipReason.KEYWORD_MISMATCH),
            evaluate(workflow, posted(text = "普通消息")),
        )
        assertEquals(
            ConditionalWorkflowEngine.Decision.Skip(ConditionalWorkflowEngine.SkipReason.SELF_NOTIFICATION),
            evaluate(workflow, posted(pkg = ownPackage)),
        )
        assertEquals(
            ConditionalWorkflowEngine.Decision.Skip(
                ConditionalWorkflowEngine.SkipReason.ONGOING_OR_SUMMARY,
            ),
            evaluate(workflow, posted(isOngoing = true)),
        )
        assertEquals(
            ConditionalWorkflowEngine.Decision.Skip(
                ConditionalWorkflowEngine.SkipReason.ONGOING_OR_SUMMARY,
            ),
            evaluate(workflow, posted(isGroupSummary = true)),
        )
    }

    @Test
    fun notificationKeywordOnlyIsCaseInsensitive() {
        val workflow = task(
            ScheduledTaskTriggerKind.NOTIFICATION,
            schedule = ScheduledTaskSchedule(notificationKeyword = "otp"),
        )
        val event = ConditionalWorkflowEngine.Event.NotificationPosted(
            packageName = "com.example.bank",
            title = "Bank",
            text = "Your OTP code",
            subText = null,
        )
        assertEquals(ConditionalWorkflowEngine.Decision.Fire, evaluate(workflow, event))
    }

    @Test
    fun notificationWithoutTargetNeverFiresAndFailsValidation() {
        val workflow = task(ScheduledTaskTriggerKind.NOTIFICATION)
        val event = ConditionalWorkflowEngine.Event.NotificationPosted(
            packageName = "com.example.app",
            title = "标题",
            text = "正文",
            subText = null,
        )
        assertEquals(
            ConditionalWorkflowEngine.Decision.Skip(
                ConditionalWorkflowEngine.SkipReason.EMPTY_NOTIFICATION_TARGET,
            ),
            evaluate(workflow, event),
        )
        assertNotNull(
            ScheduledTaskScheduleCalculator.validateSchedule(workflow.schedule, noonMs, shanghai),
        )
        assertNull(
            ScheduledTaskScheduleCalculator.validateSchedule(
                workflow.schedule.copy(notificationKeyword = "验证码"),
                noonMs,
                shanghai,
            ),
        )
    }

    @Test
    fun eventKindsHaveNoAlarmSchedule() {
        for (kind in listOf(
            ScheduledTaskTriggerKind.CHARGING_CONNECTED,
            ScheduledTaskTriggerKind.CHARGING_DISCONNECTED,
            ScheduledTaskTriggerKind.NOTIFICATION,
        )) {
            assertNull(
                ScheduledTaskScheduleCalculator.computeNextRunAt(
                    ScheduledTaskSchedule(kind = kind, notificationKeyword = "x"),
                    afterMs = noonMs,
                    defaultZone = shanghai,
                ),
            )
        }
        // 到点型工作流仍走闹钟排期。
        assertNotNull(
            ScheduledTaskScheduleCalculator.computeNextRunAt(
                ScheduledTaskSchedule(kind = ScheduledTaskTriggerKind.DAILY, hour = 9),
                afterMs = noonMs,
                defaultZone = shanghai,
            ),
        )
    }

    @Test
    fun selectFiringTaskIdsFiltersAndKeepsOrder() {
        val charging = task(ScheduledTaskTriggerKind.CHARGING_CONNECTED)
            .copy(id = "a")
        val cooled = task(ScheduledTaskTriggerKind.CHARGING_CONNECTED)
            .copy(id = "b")
        val notification = task(
            ScheduledTaskTriggerKind.NOTIFICATION,
            schedule = ScheduledTaskSchedule(notificationKeyword = "x"),
        ).copy(id = "c")
        val ids = ConditionalWorkflowEngine.selectFiringTaskIds(
            tasks = listOf(charging, cooled, notification),
            event = ConditionalWorkflowEngine.Event.ChargingConnected,
            nowMs = noonMs,
            lastFiredAtMsByTaskId = mapOf("b" to noonMs - 60_000L),
            ownPackageName = ownPackage,
            zone = shanghai,
        )
        assertEquals(listOf("a"), ids)
    }
}
