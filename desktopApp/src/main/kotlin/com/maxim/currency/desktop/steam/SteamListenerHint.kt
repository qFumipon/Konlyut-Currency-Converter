package com.maxim.currency.desktop.steam

import com.sun.jna.Memory
import com.sun.jna.platform.win32.IPHlpAPI
import com.sun.jna.platform.win32.WinError
import com.sun.jna.ptr.IntByReference

/** Scheduling only. Never grants permission to use a socket or to stop Steam. */
internal data class ListenerHint(val pid: Int, val address: List<Byte>)

internal fun steamListenerHint(port: Int): Set<ListenerHint>? = runCatching {
    readListenerHint(port) { family, buffer, size ->
        IPHlpAPI.INSTANCE.GetExtendedTcpTable(buffer, size, false,
            family, IPHlpAPI.TCP_TABLE_CLASS.TCP_TABLE_OWNER_PID_LISTENER, 0)
    }
}.getOrNull()

internal fun readListenerHint(port: Int, query: (Int, Memory?, IntByReference) -> Int): Set<ListenerHint>? {
    val listeners = mutableSetOf<ListenerHint>()
    fun matches(raw: Int) = (java.lang.Short.reverseBytes(raw.toShort()).toInt() and 0xffff) == port
    for (family in listOf(2, 23)) { // AF_INET, AF_INET6
        val size = IntByReference()
        if (query(family, null, size) != WinError.ERROR_INSUFFICIENT_BUFFER || size.value !in 4..1_048_576) return null
        Memory(size.value.toLong()).use { buffer ->
            if (query(family, buffer, size) != 0) return null
            val rows = buffer.getInt(0)
            val stride = if (family == 2) 24 else 56
            if (rows < 0 || 4L + rows.toLong() * stride > buffer.size()) return null
            if (rows > 0) {
                if (family == 2) {
                    for (row in IPHlpAPI.MIB_TCPTABLE_OWNER_PID(buffer).table) if (matches(row.dwLocalPort))
                        listeners.add(ListenerHint(row.dwOwningPid, java.nio.ByteBuffer.allocate(4).putInt(row.dwLocalAddr).array().toList()))
                } else {
                    for (row in IPHlpAPI.MIB_TCP6TABLE_OWNER_PID(buffer).table) if (matches(row.dwLocalPort))
                        listeners.add(ListenerHint(row.dwOwningPid, row.LocalAddr.toList()))
                }
            }
        }
    }
    return listeners
}
