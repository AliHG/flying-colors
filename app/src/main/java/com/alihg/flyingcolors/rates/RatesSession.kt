package com.alihg.flyingcolors.rates

import android.content.Context
import com.alihg.flyingcolors.data.isValidCurrencyCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

data class RatesState(
    val mainCurrency: String = DEFAULT_MAIN_CURRENCY,
    val table: RateTable? = null,
    val refreshing: Boolean = false,
    /** Last refresh problem, shown quietly; cached rates (if any) keep being used. */
    val error: String? = null,
)

const val DEFAULT_MAIN_CURRENCY = "EGP"

/**
 * Process-wide exchange-rate state. Loads the cached table, refreshes it at most every 12 hours
 * when the app starts, and on demand from Settings. The ledger never waits for or depends on this.
 */
object RatesSession {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(RatesState())
    val state: StateFlow<RatesState> = _state.asStateFlow()
    private var repository: RatesRepository? = null
    private var started = false

    private fun prefs(context: Context) = context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)

    fun start(context: Context) {
        if (started) return
        started = true
        val appContext = context.applicationContext
        val repo = RatesRepository(File(appContext.filesDir, "rates/latest.json")).also { repository = it }
        val main = prefs(appContext).getString("main_currency", null)?.takeIf(::isValidCurrencyCode) ?: DEFAULT_MAIN_CURRENCY
        scope.launch {
            val cached = repo.cached()
            _state.update { it.copy(mainCurrency = main, table = cached) }
            if (repo.isStale(cached, System.currentTimeMillis())) refreshNow()
        }
    }

    fun refresh() {
        scope.launch { refreshNow() }
    }

    private fun refreshNow() {
        val repo = repository ?: return
        if (_state.value.refreshing) return
        _state.update { it.copy(refreshing = true, error = null) }
        val result = runCatching { repo.refresh(System.currentTimeMillis()) }
        _state.update { current ->
            result.fold(
                onSuccess = { current.copy(table = it, refreshing = false, error = null) },
                onFailure = {
                    current.copy(
                        refreshing = false,
                        error = if (it is InvalidRatesException) it.message else "Couldn't reach the rate service. Check your connection.",
                    )
                },
            )
        }
    }

    fun setMainCurrency(context: Context, code: String) {
        val clean = code.trim().uppercase()
        require(isValidCurrencyCode(clean)) { "Unknown currency code." }
        prefs(context).edit().putString("main_currency", clean).apply()
        _state.update { it.copy(mainCurrency = clean) }
    }
}
