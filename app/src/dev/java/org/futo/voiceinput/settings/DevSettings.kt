package org.futo.voiceinput.settings

import androidx.compose.runtime.Composable
import org.futo.voiceinput.settings.pages.SettingsSeparator
import org.futo.voiceinput.settings.pages.TRIAL_PERIOD_DAYS

@Composable
fun DevOnlySettings() {
    val daysInstalled = useNumberOfDaysInstalled()

    SettingsSeparator("Payment testing [Developer Build only]")
    SettingToggleDataStore(
        "Show payment notice despite not being past $TRIAL_PERIOD_DAYS days",
        FORCE_SHOW_NOTICE,
        subtitle = "You are currently at ${daysInstalled.value} days",
    )
    SettingToggleDataStore(
        "Is paid?",
        IS_ALREADY_PAID
    )

    val reminder = useDataStore(NOTICE_REMINDER_TIME)
    val currTime = System.currentTimeMillis() / 1000L

    val subtitleValue = if (reminder.value > currTime) {
        val diffDays = (reminder.value - currTime) / 60.0 / 60.0 / 24.0
        "Reminding in ${"%.2f".format(diffDays)} days"
    } else {
        "Reminder unset"
    }
    SettingToggleRaw(
        "Reminder Time",
        reminder.value > currTime,
        {
            if (!it) {
                reminder.setValue(0L)
            }
        },
        subtitleValue,
        reminder.value <= currTime,
        { }
    )
}
