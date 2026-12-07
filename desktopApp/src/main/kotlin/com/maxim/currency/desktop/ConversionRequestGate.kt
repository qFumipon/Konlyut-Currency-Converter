package com.maxim.currency.desktop

import java.util.concurrent.atomic.AtomicLong

/** An older selection read must never replace a newer popup result. */
internal class ConversionRequestGate {
    private val current = AtomicLong()
    fun begin(): Long = current.incrementAndGet()
    fun isCurrent(request: Long): Boolean = request == current.get()
}
