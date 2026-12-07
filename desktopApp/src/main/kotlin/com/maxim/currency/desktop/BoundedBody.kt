package com.maxim.currency.desktop

import java.io.IOException
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.util.concurrent.Flow

/** Enforce the limit on received chunks, including responses without Content-Length. */
internal fun boundedBody(limit: Int) = HttpResponse.BodyHandler<ByteArray> {
    val bytes = HttpResponse.BodySubscribers.ofByteArray()
    object : HttpResponse.BodySubscriber<ByteArray> by bytes {
        private lateinit var subscription: Flow.Subscription
        private var remaining = limit.toLong()
        override fun onSubscribe(s: Flow.Subscription) {
            subscription = s
            bytes.onSubscribe(s)
        }
        override fun onNext(chunk: List<ByteBuffer>) {
            remaining -= chunk.sumOf { it.remaining().toLong() }
            if (remaining < 0) {
                subscription.cancel()
                bytes.onError(IOException("Response too large"))
            } else bytes.onNext(chunk)
        }
    }
}
