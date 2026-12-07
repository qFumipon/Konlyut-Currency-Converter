package com.maxim.currency

import com.google.gson.JsonObject
import com.maxim.currency.data.*
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
class RatesRepositoryTest {
    @get:Rule val folder=TemporaryFolder()
    private var now=1_790_000_100L
    private fun payload(time: Long=1_790_000_000): String = JsonObject().apply {
        addProperty("result","success");addProperty("base_code","USD");addProperty("time_last_update_unix",time);addProperty("time_next_update_unix",time+86400)
        add("rates",JsonObject().apply {
            addProperty("USD",1)
            listOf("RUB", "KZT", "EUR", "CNY").forEach { addProperty(it, "1.25") }
            repeat(100) {i->addProperty("A"+('A'+i/26)+('A'+i%26),"1.25") }
        })
    }.toString()
    private fun funPayload(time: Long=1_790_000_000): String = JsonObject().apply {
        addProperty("base", "USD"); addProperty("timestamp", time)
        add("rates", JsonObject().apply {
            addProperty("USD", 1)
            listOf("RUB", "KZT", "EUR", "CNY").forEach { addProperty(it, "1.25") }
            repeat(100) { i -> addProperty("A"+('A'+i/26)+('A'+i%26), "1.25") }
        })
    }.toString()
    @Test fun offlineRestartRetainsSuccessfulSnapshot() = runBlocking {
        var online=true;var requests=0
        val client=OkHttpClient.Builder().addInterceptor {chain->
            requests++;if(!online) throw IOException("offline")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(payload().toResponseBody()).build()
        }.build()
        val first=RatesRepository(folder.root,client) {now}
        first.selectSource(RateSources.OPEN_API)
        first.refresh();val saved=first.state.value.snapshot!!
        first.refresh();assertEquals(1,requests)
        now+=86401;online=false
        val reopened=RatesRepository(folder.root,client) {now}
        reopened.selectSource(RateSources.OPEN_API)
        reopened.refresh()
        assertEquals(saved,reopened.state.value.snapshot)
        assertEquals(RateError.NETWORK,reopened.state.value.error)
        assertFalse(reopened.state.value.refreshing)
    }
    @Test fun invalidResponseCannotReplaceGoodCache() = runBlocking {
        var body=payload()
        val client=OkHttpClient.Builder().addInterceptor {chain->Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body.toResponseBody()).build()}.build()
        val repository=RatesRepository(folder.root,client) {now}
        repository.selectSource(RateSources.OPEN_API)
        repository.refresh();val saved=repository.state.value.snapshot
        now+=120;body="""{"result":"error"}"""
        repository.refresh(force=true)
        assertEquals(saved,repository.state.value.snapshot);assertEquals(RateError.INVALID,repository.state.value.error)
        val reopened=RatesRepository(folder.root,client) {now}
        reopened.selectSource(RateSources.OPEN_API)
        reopened.refresh();assertEquals(saved,reopened.state.value.snapshot)
    }
    @Test fun reconnectionRetriesNetworkFailureAndManualRequestsAreThrottled() = runBlocking {
        var online=false;var requests=0
        val client=OkHttpClient.Builder().addInterceptor {chain->requests++;if(!online) throw IOException();Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(payload().toResponseBody()).build()}.build()
        val repository=RatesRepository(folder.root,client) {now}
        repository.selectSource(RateSources.OPEN_API)
        repository.refresh();repository.refresh(force=true);assertEquals(2,requests)
        now+=61;online=true;repository.refresh(reconnected=true)
        assertEquals(3,requests);assertNotNull(repository.state.value.snapshot)
    }
    @Test fun fallbackKeepsPreferredSourceAndRecordsActualOrigin() = runBlocking {
        var funAvailable=false
        val client=OkHttpClient.Builder().addInterceptor { chain ->
            val isFun=chain.request().url.host == "api.exchangerate.fun"
            if(isFun && !funAvailable) throw IOException("unavailable")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body((if(isFun) funPayload() else payload()).toResponseBody()).build()
        }.build()
        val repository=RatesRepository(folder.root,client) {now}
        repository.refresh()
        assertEquals(RateSources.OPEN_API, repository.state.value.snapshot?.sourceId)
        assertTrue(folder.root.resolve("rates-v2.json").exists())
        now+=901; funAvailable=true
        repository.refresh()
        assertEquals(RateSources.FUN, repository.state.value.snapshot?.sourceId)
    }
    @Test fun sourceSwitchDiscardsTheOldInFlightResponse() = runBlocking {
        val entered=CountDownLatch(1); val release=CountDownLatch(1)
        val client=OkHttpClient.Builder().addInterceptor { chain ->
            val isFun=chain.request().url.host == "api.exchangerate.fun"
            if(isFun) { entered.countDown(); check(release.await(5,TimeUnit.SECONDS)) }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body((if(isFun) funPayload() else payload()).toResponseBody()).build()
        }.build()
        val repository=RatesRepository(folder.root,client) {now}
        val old=async(Dispatchers.Default) { repository.refresh() }
        assertTrue(entered.await(5,TimeUnit.SECONDS))
        repository.selectSource(RateSources.OPEN_API)
        release.countDown()
        old.await()
        assertNull(repository.state.value.snapshot)
        repository.refresh()
        assertEquals(RateSources.OPEN_API,repository.state.value.snapshot?.sourceId)
    }
    @Test fun oldAtomicCacheIsReadWithoutChangingItsSource() = runBlocking {
        folder.root.resolve("rates-v1.json").writeText(JsonObject().apply {
            addProperty("fetchedAt", now)
            addProperty("payload", payload())
        }.toString())
        var requests=0
        val client=OkHttpClient.Builder().addInterceptor { requests++; throw IOException("no network") }.build()
        val repository=RatesRepository(folder.root,client) {now}
        repository.selectSource(RateSources.OPEN_API)
        repository.refresh()
        assertEquals(0,requests)
        assertEquals(RateSources.OPEN_API,repository.state.value.snapshot?.sourceId)
        assertEquals(1_790_000_000L,repository.state.value.snapshot?.rateTime)
    }
}
