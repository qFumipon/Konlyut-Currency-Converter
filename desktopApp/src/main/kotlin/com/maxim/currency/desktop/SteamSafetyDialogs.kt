package com.maxim.currency.desktop

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.maxim.currency.desktop.steam.SteamStopPlan
import com.maxim.currency.desktop.steam.SteamStopState

private fun tr(russian: Boolean, ru: String, en: String) = if (russian) ru else en

internal fun steamStillDebugging(russian: Boolean) = tr(russian,
    "Steam продолжает работать в режиме отладки. Чтобы завершить этот режим, полностью закройте Steam. Пока интеграция включена, Konlyut может восстановить отладку при следующем запуске Steam.",
    "Steam is still running in debug mode. Fully exit Steam to end debugging. While integration is enabled, Konlyut may restore debugging the next time Steam starts.")

@Composable internal fun SteamRiskDialog(russian: Boolean, initialCloseSteam: Boolean, dismiss: () -> Unit,
    accept: ((Boolean) -> Unit)? = null) {
    var closeSteam by remember { mutableStateOf(initialCloseSteam) }
    fun t(ru: String, en: String) = tr(russian, ru, en)
    DesktopDialog(onDismissRequest = dismiss,
        title = { Text(t("Безопасность Steam-интеграции", "Steam integration security")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(t(
                    "Для отображения пересчитанных цен Konlyut использует специальный режим отладки Steam. Другие программы на компьютере потенциально могут получить доступ к этому интерфейсу. Это создаёт риск для аккаунта.",
                    "Konlyut uses Steam's debug mode to display converted prices. Other programs on this computer may be able to access the debugger, which poses a risk to your account."))
                Text(t(
                    "При включённой интеграции Konlyut может автоматически перезапустить работающий Steam в режиме отладки после входа в аккаунт. Закрытый Steam не запускается.",
                    "When integration is enabled, Konlyut may automatically restart a running Steam client in debug mode after sign-in. It will not open a closed client."))
                Text(t(
                    "Konlyut не собирает данные аккаунта, пароли и платёжную информацию и не вмешивается в работу игр и античитов.",
                    "Konlyut does not collect account details, passwords or payment information or interfere with games and anti-cheat software."))
                Text(t(
                    "Использование интеграции добровольно. Чтобы сократить время работы отладчика, разрешите Konlyut штатно закрывать запущенный им отладочный Steam при полном выходе. При неизвестном состоянии или внешнем запуске потребуется отдельное подтверждение. После сбоя Steam может остаться в режиме отладки.",
                    "Integration is optional. To shorten debugger exposure, allow Konlyut to close the debug Steam session it launched when you fully exit. Uncertain activity or an externally launched session requires separate confirmation. Steam can remain in debug mode after a crash."))
                if (accept != null) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(closeSteam, { closeSteam = it })
                    Text(t("Автоматически закрывать Steam при выходе из Konlyut",
                        "Automatically close Steam when Konlyut exits"), Modifier.clickable { closeSteam = !closeSteam })
                }
            }
        },
        confirmButton = { DesktopButton({ if (accept == null) dismiss() else accept(closeSteam) }, primary = true) {
            Text(if (accept == null) t("Понятно", "OK") else t("Понимаю риски, включить", "Accept risks and enable"))
        } },
        dismissButton = if (accept == null) null else ({
            DesktopButton(dismiss) { Text(t("Отмена", "Cancel")) }
        }))
}

@Composable internal fun SteamStopDialog(russian: Boolean, plan: SteamStopPlan?, error: String?, onExit: Boolean,
    cancel: () -> Unit, leaveRunning: () -> Unit, confirm: () -> Unit, disableReminderAndExit: () -> Boolean) {
    fun t(ru: String, en: String) = tr(russian, ru, en)
    var saveFailed by remember { mutableStateOf(false) }
    val canStop = plan?.state == SteamStopState.CONFIRM && error == null
    val reason = when {
        error == "shutdown_timeout" -> t("Steam не завершился за отведённое время.", "Steam did not exit before the timeout.")
        error == "port_unconfirmed" -> t("Исчезновение отладочного порта не подтверждено.", "Closure of the debugging port could not be verified.")
        error == "listener_changed" -> t("Отладочный процесс изменился во время проверки.", "The debug process changed during verification.")
        error == "steam_busy" || plan?.state == SteamStopState.BUSY -> t(
            "Обнаружена активность Steam, которую выход может прервать.",
            "Steam is busy and exiting could interrupt its activity.")
        error != null -> t("Подтвердить штатное завершение Steam не удалось.", "A clean Steam shutdown could not be verified.")
        plan?.state == SteamStopState.UNVERIFIED -> t(
            "Не удалось проверить отладочный порт или принадлежность процесса.",
            "The debugging port or its owner could not be verified.")
        canStop -> t("Подтвердите, что игры закрыты, а загрузки и обновления Steam завершились.",
            "Confirm that games are closed and Steam downloads and updates have finished.")
        else -> ""
    }
    val debugWarning = if (error != null || plan?.state == SteamStopState.UNVERIFIED)
        t("Если Steam остался в режиме отладки, штатно закройте его и запустите обычным способом.",
            "If Steam is still in debug mode, exit it normally and start it again without debugging.")
    else steamStillDebugging(russian)
    DesktopDialog(onDismissRequest = cancel,
        title = { Text(t("Отладочный сеанс Steam", "Steam debug session")) },
        text = {
            val saveError = if (saveFailed) t("Не удалось сохранить настройку напоминания.",
                "Could not save the reminder setting.") else ""
            Text(listOf(reason, debugWarning, saveError).filter(String::isNotEmpty).joinToString("\n\n"), Modifier.verticalScroll(rememberScrollState()))
        },
        confirmButton = {
                if (canStop) DesktopButton(confirm, guarded = true) { Text(if (onExit) t("Закрыть Steam и выйти", "Close Steam and exit")
                    else t("Закрыть Steam", "Close Steam")) }
                DesktopButton(leaveRunning, primary = true) { Text(if (onExit) t("Выйти только из Konlyut", "Exit Konlyut only")
                    else t("Оставить Steam запущенным", "Leave Steam running")) }
                if (onExit && error == null && plan?.state == SteamStopState.LEAVE_RUNNING) {
                    DesktopButton({ saveFailed = !disableReminderAndExit() }) {
                        Text(t("Больше не упоминать", "Don't remind me again"))
                    }
                }
                if (onExit) DesktopButton(cancel) { Text(t("Отменить выход", "Cancel exit")) }
        })
}

