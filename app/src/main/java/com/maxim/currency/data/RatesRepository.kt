package com.maxim.currency.data

import android.util.AtomicFile
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Android storage and HTTP adapter for the shared, JVM-compatible source decoders. */
class RatesRepository(directory: File,
    private val client: OkHttpClient = OkHttpClient.Builder().connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS).callTimeout(25, TimeUnit.SECONDS).build(),
    private val clock: () -> Long = { Instant.now().epochSecond }
) {
    private val file = AtomicFile(File(directory, "rates-v2.json"))
    private val legacy = AtomicFile(File(directory, "rates-v1.json"))
    private val mutex = Mutex()
    private val mutable = MutableStateFlow(RateState())
    val state = mutable.asStateFlow()
    @Volatile private var preferredSourceId = RateSources.FUN
    @Volatile private var selectionGeneration = 0L
    private var loaded = false
    private val lastAttempt = ConcurrentHashMap<String, Long>()

    fun selectSource(id: String): Boolean {
        val source = RateSources.source(id)
        if (preferredSourceId == source.id) return false
        preferredSourceId = source.id
        selectionGeneration++
        // A deliberate source switch is not a rapid repeat request for that source.
        lastAttempt.remove(source.id)
        return true
    }

    suspend fun refresh(force: Boolean = false, reconnected: Boolean = false) = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (!loaded) loadCached()
            val now = clock()
            val selected = preferredSourceId
            val generation = selectionGeneration
            val source = RateSources.source(selected)
            val current = mutable.value.snapshot
            val previousAttempt = lastAttempt[selected] ?: 0L
            if (now - previousAttempt in 0..59) return@withContext
            val due = current?.let {
                if (it.timestampPrecision == "date") it.fetchedAt + source.periodSeconds
                else it.nextUpdate
            }
            if (!force && current?.sourceId == selected && due != null && now < due) return@withContext
            if (!force && !(reconnected && mutable.value.error == RateError.NETWORK) &&
                now - previousAttempt in 0..899) return@withContext
            lastAttempt[selected] = now
            mutable.value = mutable.value.copy(refreshing = true, error = null)
            var failure: RateError? = null
            // A preferred source is tried first, then one fallback. No parallel request fan-out.
            val choices = listOf(source, RateSources.all.first { it.id != selected })
            try {
                for (choice in choices) {
                    if (generation != selectionGeneration || selected != preferredSourceId) return@withContext
                    try {
                        val payload = client.newCall(Request.Builder().url(choice.endpoint).build()).execute().use { response ->
                            if (response.code == 429) { failure = RateError.LIMITED; return@use null }
                            if (!response.isSuccessful) { failure = RateError.NETWORK; return@use null }
                            response.body.string().takeIf { it.length < 1_000_000 }
                        } ?: continue
                        val snapshot = try { RateSources.parse(choice.id, payload, now) }
                            catch (_: Exception) { failure = RateError.INVALID; continue }
                        if (generation != selectionGeneration || selected != preferredSourceId) return@withContext
                        val old = mutable.value.snapshot
                        if (old?.sourceId == choice.id && snapshot.rateTime < old.rateTime) {
                            failure = RateError.INVALID; continue
                        }
                        val json = JsonObject().apply {
                            addProperty("sourceId", choice.id)
                            addProperty("fetchedAt", now)
                            addProperty("payload", payload)
                        }.toString()
                        val output = file.startWrite()
                        try { output.write(json.toByteArray(Charsets.UTF_8)); file.finishWrite(output) }
                        catch (e: Exception) { file.failWrite(output); throw e }
                        mutable.value = RateState(snapshot, refreshing = true)
                        return@withContext
                    } catch (e: CancellationException) { throw e }
                    catch (_: java.io.IOException) { failure = RateError.NETWORK }
                    catch (_: Exception) { failure = RateError.INVALID }
                }
                mutable.value = mutable.value.copy(error = failure ?: RateError.NETWORK)
            } finally { mutable.value = mutable.value.copy(refreshing = false) }
        }
    }

    private fun loadCached() {
        loaded = true
        fun read(atomic: AtomicFile, source: String?): RateSnapshot? = runCatching {
            if (!atomic.baseFile.exists() && !File(atomic.baseFile.path + ".bak").exists()) return@runCatching null
            val root = JsonParser.parseString(atomic.openRead().bufferedReader().use { it.readText() }).asJsonObject
            val id = source ?: root.get("sourceId")?.asString ?: error("Missing source")
            RateSources.parse(id, root["payload"].asString, root["fetchedAt"].asLong)
        }.getOrNull()
        val cached = read(file, null) ?: read(legacy, RateSources.OPEN_API)
        if (cached != null) mutable.value = RateState(cached)
        else if (file.baseFile.exists() || legacy.baseFile.exists())
            mutable.value = RateState(error = RateError.CACHE)
    }
}
