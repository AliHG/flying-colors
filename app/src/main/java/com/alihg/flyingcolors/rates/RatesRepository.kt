package com.alihg.flyingcolors.rates

import org.json.JSONObject
import java.io.File
import java.math.BigDecimal
import java.net.HttpURLConnection
import java.net.URL

/** Downloads the raw rate table. Swappable so tests never touch the network. */
fun interface RateFetcher {
    fun fetch(): String
}

/**
 * open.er-api.com free endpoint (Exchange Rate API). No API key, no account, nothing about the user is sent:
 * it's a plain GET for the public USD table. Their terms ask for attribution, shown in Settings.
 */
class OpenErApiFetcher : RateFetcher {
    override fun fetch(): String {
        val connection = URL(ENDPOINT).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/json")
            val code = connection.responseCode
            check(code == 200) { "Rate service answered $code." }
            val body = connection.inputStream.use { it.readBytes() }
            check(body.size < 256 * 1024) { "Rate service response was unexpectedly large." }
            return body.toString(Charsets.UTF_8)
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        const val ENDPOINT = "https://open.er-api.com/v6/latest/USD"
        const val ATTRIBUTION_TEXT = "Rates by Exchange Rate API"
        const val ATTRIBUTION_URL = "https://www.exchangerate-api.com"
    }
}

class InvalidRatesException(message: String) : Exception(message)

/** Parses and sanity-checks the provider's JSON. Anything odd is rejected rather than shown as a wrong total. */
fun parseOpenErApi(json: String, fetchedAtEpochMs: Long): RateTable {
    val root = try {
        JSONObject(json)
    } catch (e: Exception) {
        throw InvalidRatesException("The rate service sent something unreadable.")
    }
    if (root.optString("result") != "success") throw InvalidRatesException("The rate service reported an error.")
    val base = root.optString("base_code")
    if (base != "USD") throw InvalidRatesException("Unexpected base currency.")
    val updated = root.optLong("time_last_update_unix", 0L)
    if (updated <= 0L) throw InvalidRatesException("Rates have no update time.")
    val ratesJson = root.optJSONObject("rates") ?: throw InvalidRatesException("No rates in the response.")
    val rates = buildMap {
        for (code in ratesJson.keys()) {
            if (!code.matches(Regex("[A-Z]{3}"))) continue
            val value = runCatching { BigDecimal(ratesJson.get(code).toString()) }.getOrNull() ?: continue
            if (value.signum() > 0 && value < BigDecimal("1000000000")) put(code, value)
        }
    }
    if (rates["USD"]?.compareTo(BigDecimal.ONE) != 0) throw InvalidRatesException("Rates are inconsistent.")
    if (rates.size < 30) throw InvalidRatesException("Too few rates in the response.")
    return RateTable(base, rates, providerUpdatedAtEpochMs = updated * 1000, fetchedAtEpochMs = fetchedAtEpochMs)
}

/**
 * Keeps the latest good rate table in a small cache file (public data, so not in the encrypted ledger).
 * A failed or invalid download never replaces a good cached table.
 */
class RatesRepository(
    private val cacheFile: File,
    private val fetcher: RateFetcher = OpenErApiFetcher(),
) {
    fun cached(): RateTable? = runCatching {
        if (!cacheFile.exists()) return null
        val o = JSONObject(cacheFile.readText())
        val ratesJson = o.getJSONObject("rates")
        RateTable(
            baseCode = o.getString("base"),
            rates = ratesJson.keys().asSequence().associateWith { BigDecimal(ratesJson.getString(it)) },
            providerUpdatedAtEpochMs = o.getLong("providerUpdatedAt"),
            fetchedAtEpochMs = o.getLong("fetchedAt"),
        )
    }.getOrNull()

    fun isStale(table: RateTable?, nowEpochMs: Long): Boolean =
        table == null || nowEpochMs - table.fetchedAtEpochMs >= STALE_AFTER_MS || nowEpochMs < table.fetchedAtEpochMs

    /** Downloads, validates and caches a fresh table. Throws on failure; the old cache stays. */
    fun refresh(nowEpochMs: Long): RateTable {
        val table = parseOpenErApi(fetcher.fetch(), nowEpochMs)
        val json = JSONObject()
            .put("base", table.baseCode)
            .put("providerUpdatedAt", table.providerUpdatedAtEpochMs)
            .put("fetchedAt", table.fetchedAtEpochMs)
            .put("rates", JSONObject(table.rates.mapValues { it.value.toPlainString() }))
        cacheFile.parentFile?.mkdirs()
        val temp = File(cacheFile.path + ".tmp")
        temp.writeText(json.toString())
        check(temp.renameTo(cacheFile) || (cacheFile.delete() && temp.renameTo(cacheFile))) { "Couldn't save rates." }
        return table
    }

    companion object {
        /** The provider updates once a day; checking twice a day is plenty. */
        const val STALE_AFTER_MS = 12 * 60 * 60 * 1000L
    }
}
