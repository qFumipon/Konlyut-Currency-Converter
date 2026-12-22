package com.maxim.currency.desktop.steam

import com.sun.jna.platform.win32.Advapi32
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.Psapi
import com.sun.jna.platform.win32.WinBase
import com.sun.jna.platform.win32.WinError
import com.sun.jna.platform.win32.WinNT
import com.sun.jna.platform.win32.WinReg
import com.sun.jna.ptr.IntByReference
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

internal data class SteamPresence(val running: Boolean, val client: ProcessImage? = null, val sampled: Boolean = true)

/** Discovery hints only. Shutdown, launch and ownership checks never use this cache. */
internal class SteamStartDetection(private val host: SteamHost) {
    private var absentUntil = Long.MIN_VALUE
    private var previousIds: Set<Int>? = null
    private var tracked: ProcessImage? = null

    fun discover(now: Long, notified: Boolean): SteamPresence {
        val last = tracked
        if (last != null && (!notified || host.activePidMatches(last)) && host.stillRunning(last))
            return SteamPresence(true, last)
        val ids = host.processIds()
        val prior = previousIds
        previousIds = ids
        if (!notified && now < absentUntil && prior != null && ids != null && prior.containsAll(ids))
            return SteamPresence(false, sampled = false)
        val result = host.findClient()
        tracked = result.client
        absentUntil = if (result.running) Long.MIN_VALUE else now + 1_500
        return result
    }
}

internal fun windowsProcessIds(): Set<Int>? = runCatching {
    val ids = IntArray(4096)
    val bytes = IntByReference()
    val capacity = ids.size * Int.SIZE_BYTES
    if (!Psapi.INSTANCE.EnumProcesses(ids, capacity, bytes) || bytes.value !in 4 until capacity ||
        bytes.value % Int.SIZE_BYTES != 0) return null
    buildSet { for (index in 0 until bytes.value / Int.SIZE_BYTES) add(ids[index]) }
}.getOrNull()

// The notification is one-shot. Arm it again before delivering an event, so
// a second write during the coalescing interval will leave the event signalled.
internal suspend fun consumeSteamChanges(arm: () -> Unit, waitForChange: () -> Boolean, onChange: () -> Unit) {
    arm()
    while (currentCoroutineContext().isActive) {
        if (!waitForChange()) continue
        if (!currentCoroutineContext().isActive) break
        arm()
        onChange()
        delay(100)
    }
}

/** Windows signals writes, not successful login. Only request KEY_NOTIFY.
 * The IO worker owns both handles and releases them on cancellation or key removal.
 * The monitor's own timer continues independently even if the key does not exist. */
internal suspend fun watchSteamKey(keyName: String, onChange: () -> Unit) {
    val kernel = Kernel32.INSTANCE
    val event = checkNotNull(kernel.CreateEvent(null, false, false, null))
    try {
        val key = Advapi32Util.registryGetKey(WinReg.HKEY_CURRENT_USER, keyName, WinNT.KEY_NOTIFY).value
        try {
            val filter = WinNT.REG_NOTIFY_CHANGE_LAST_SET or WinNT.REG_NOTIFY_THREAD_AGNOSTIC
            consumeSteamChanges(arm = {
                val code = Advapi32.INSTANCE.RegNotifyChangeKeyValue(key, false, filter, event, true)
                if (code != 0) throw com.sun.jna.platform.win32.Win32Exception(code)
            }, waitForChange = {
                when (kernel.WaitForSingleObject(event, 500)) {
                    WinBase.WAIT_OBJECT_0 -> true
                    WinError.WAIT_TIMEOUT -> false
                    else -> throw com.sun.jna.platform.win32.Win32Exception(kernel.GetLastError())
                }
            }, onChange = onChange)
        } finally { Advapi32Util.registryCloseKey(key) }
    } finally { kernel.CloseHandle(event) }
}
