package com.flowpilot.app.engine

import com.flowpilot.app.data.model.ActionType
import com.flowpilot.app.data.model.Automation
import com.flowpilot.app.data.model.TriggerEvent
import com.google.common.truth.Truth.assertThat
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Test

class ScheduleAlarmSchedulerTest {

    private val zone: ZoneId = ZoneId.of("Europe/Istanbul")

    private fun scheduleRule(
        id: String,
        minute: Int,
        days: Set<Int> = emptySet(),
        enabled: Boolean = true,
    ) = Automation(
        id = id,
        name = id,
        appPackage = "",
        triggerEvent = TriggerEvent.TIME_SCHEDULE,
        scheduledMinute = minute,
        scheduledDays = days,
        action = ActionType.SOUND_PROFILE_SILENT,
        enabled = enabled,
        createdAt = 1L,
    )

    @Test
    fun nextTrigger_picksUpcomingSameDayMinute() {
        val now = ZonedDateTime.of(2026, 12, 3, 21, 30, 15, 0, zone)
        val expected = ZonedDateTime.of(2026, 12, 3, 22, 0, 0, 0, zone)
            .toInstant().toEpochMilli() + ScheduleAlarmScheduler.WAKE_BUFFER_MS

        val actual = ScheduleAlarmScheduler.nextTriggerEpochMillis(
            rules = listOf(scheduleRule("night", 22 * 60)),
            now = now,
        )

        assertThat(actual).isEqualTo(expected)
    }

    @Test
    fun nextTrigger_skipsCurrentMinuteToNextDay() {
        val now = ZonedDateTime.of(2026, 12, 3, 22, 0, 10, 0, zone)
        val expected = ZonedDateTime.of(2026, 12, 4, 22, 0, 0, 0, zone)
            .toInstant().toEpochMilli() + ScheduleAlarmScheduler.WAKE_BUFFER_MS

        val actual = ScheduleAlarmScheduler.nextTriggerEpochMillis(
            rules = listOf(scheduleRule("night", 22 * 60)),
            now = now,
        )

        assertThat(actual).isEqualTo(expected)
    }

    @Test
    fun nextTrigger_respectsWeekdayFilterAcrossWeekend() {
        // 2026-12-04 is Friday (dayOfWeek = 5)
        val fridayNight = ZonedDateTime.of(2026, 12, 4, 23, 0, 0, 0, zone)
        val mondayMorning = ZonedDateTime.of(2026, 12, 7, 8, 30, 0, 0, zone)
            .toInstant().toEpochMilli() + ScheduleAlarmScheduler.WAKE_BUFFER_MS

        val actual = ScheduleAlarmScheduler.nextTriggerEpochMillis(
            rules = listOf(scheduleRule("work", 8 * 60 + 30, days = setOf(1, 2, 3, 4, 5))),
            now = fridayNight,
        )

        assertThat(actual).isEqualTo(mondayMorning)
    }

    @Test
    fun nextTrigger_choosesEarliestEnabledRuleAndIgnoresDisabled() {
        val now = ZonedDateTime.of(2026, 12, 3, 10, 0, 0, 0, zone)
        val expected = ZonedDateTime.of(2026, 12, 3, 12, 15, 0, 0, zone)
            .toInstant().toEpochMilli() + ScheduleAlarmScheduler.WAKE_BUFFER_MS

        val actual = ScheduleAlarmScheduler.nextTriggerEpochMillis(
            rules = listOf(
                scheduleRule("disabled", 11 * 60, enabled = false),
                scheduleRule("late", 18 * 60),
                scheduleRule("soon", 12 * 60 + 15),
            ),
            now = now,
        )

        assertThat(actual).isEqualTo(expected)
    }

    @Test
    fun nextTrigger_returnsNullWhenNoEnabledSchedulesExist() {
        val now = ZonedDateTime.of(2026, 12, 3, 10, 0, 0, 0, zone)
        val actual = ScheduleAlarmScheduler.nextTriggerEpochMillis(
            rules = listOf(scheduleRule("disabled", 11 * 60, enabled = false)),
            now = now,
        )
        assertThat(actual).isNull()
    }
}
