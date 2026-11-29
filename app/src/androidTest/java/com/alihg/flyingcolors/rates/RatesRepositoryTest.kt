package com.alihg.flyingcolors.rates

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.math.BigDecimal

/** Parsing, validation and caching with a fake fetcher (no network) and a temporary cache file. */
@RunWith(AndroidJUnit4::class)
class RatesRepositoryTest {
    private val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "rates-test")
    private val cache = File(dir, "latest.json")

    @Before @After fun clean() {
        dir.deleteRecursively()
    }

    /** Shaped like the real open.er-api.com response, with 35 currencies. */
    private fun providerJson(
        result: String = "success",
        base: String = "USD",
        egp: String = "54.822326",
        extra: Map<String, Any> = emptyMap(),
    ): String {
        val rates = JSONObject().put("USD", 1).put("EGP", BigDecimal(egp)).put("EUR", 0.913638)
        (0 until 32).forEach { i -> rates.put("Q${'A' + i / 26}${'A' + i % 26}", 2.5) } // 32 filler codes to pass the size check
        extra.forEach { (k, v) -> rates.put(k, v) }
        return JSONObject()
            .put("result", result)
            .put("base_code", base)
            .put("time_last_update_unix", 1_795_910_551L)
            .put("rates", rates)
            .toString()
    }

    @Test fun parsesRealShape() {
        val table = parseOpenErApi(providerJson(), fetchedAtEpochMs = 42L)
        assertEquals("USD", table.baseCode)
        assertEquals(0, BigDecimal("54.822326").compareTo(table.rates["EGP"]))
        assertEquals(1_795_910_551_000L, table.providerUpdatedAtEpochMs)
        assertEquals(42L, table.fetchedAtEpochMs)
    }

    @Test fun rejectsErrorsAndNonsense() {
        val bad = listOf(
            providerJson(result = "error"),
            providerJson(base = "EUR"),
            "not json",
            JSONObject().put("result", "success").put("base_code", "USD").toString(),
        )
        for (json in bad) {
            try {
                parseOpenErApi(json, 0L)
                fail("Should reject: ${json.take(40)}")
            } catch (expected: InvalidRatesException) {
            }
        }
    }

    @Test fun dropsNegativeZeroAndMalformedRates() {
        val table = parseOpenErApi(providerJson(extra = mapOf("NEG" to -1, "ZER" to 0, "lower" to 3)), 0L)
        assertFalse(table.rates.containsKey("NEG"))
        assertFalse(table.rates.containsKey("ZER"))
        assertFalse(table.rates.containsKey("lower"))
    }

    @Test fun refreshCachesAndReloads() {
        val repo = RatesRepository(cache) { providerJson() }
        assertNull(repo.cached())
        assertTrue(repo.isStale(null, 0L))

        repo.refresh(nowEpochMs = 1_000L)
        val reloaded = RatesRepository(cache) { error("must not fetch") }.cached()!!
        assertEquals(0, BigDecimal("54.822326").compareTo(reloaded.rates["EGP"]))
        assertEquals(1_000L, reloaded.fetchedAtEpochMs)
        assertFalse(repo.isStale(reloaded, 1_000L + RatesRepository.STALE_AFTER_MS - 1))
        assertTrue(repo.isStale(reloaded, 1_000L + RatesRepository.STALE_AFTER_MS))
    }

    @Test fun failedRefreshKeepsTheGoodCache() {
        RatesRepository(cache) { providerJson(egp = "50") }.refresh(1_000L)
        val offline = RatesRepository(cache) { throw java.io.IOException("offline") }
        try {
            offline.refresh(2_000L)
            fail("Expected failure")
        } catch (expected: java.io.IOException) {
        }
        val broken = RatesRepository(cache) { providerJson(result = "error") }
        try {
            broken.refresh(3_000L)
            fail("Expected failure")
        } catch (expected: InvalidRatesException) {
        }
        assertEquals(0, BigDecimal("50").compareTo(offline.cached()!!.rates["EGP"]))
    }
}
