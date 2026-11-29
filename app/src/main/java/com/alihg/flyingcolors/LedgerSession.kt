package com.alihg.flyingcolors

import android.content.Context
import android.util.Log
import com.alihg.flyingcolors.data.LedgerDatabaseOpener
import com.alihg.flyingcolors.data.LedgerRepository
import com.alihg.flyingcolors.data.OpenResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface StartupState {
    data object Opening : StartupState
    class Ready(val repository: LedgerRepository) : StartupState
    class Problem(val result: OpenResult) : StartupState
}

/**
 * Opens the ledger once per process, off the main thread, and keeps it open across screen rotations.
 * The UI observes [state] and shows a recovery screen instead of crashing if the key is unusable.
 */
object LedgerSession {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<StartupState>(StartupState.Opening)
    val state: StateFlow<StartupState> = _state.asStateFlow()
    private var started = false

    fun start(context: Context) {
        if (started) return
        started = true
        val appContext = context.applicationContext
        _state.value = StartupState.Opening
        scope.launch {
            val result = LedgerDatabaseOpener(appContext).open()
            _state.value = when (result) {
                is OpenResult.Ready -> {
                    val repository = LedgerRepository(result.database)
                    val now = System.currentTimeMillis()
                    repository.ensureDefaultAccount(now)
                    repository.ensureDefaultCategories(now)
                    StartupState.Ready(repository)
                }
                else -> {
                    // Log the type only; never the key or data.
                    Log.w("FlyingColors", "Ledger could not be opened: ${result::class.simpleName}")
                    StartupState.Problem(result)
                }
            }
        }
    }

    fun retry(context: Context) {
        if (_state.value is StartupState.Ready) return
        started = false
        start(context)
    }

    /** After explicit user confirmation only: set unreadable data aside and start an empty ledger. */
    fun startOver(context: Context) {
        if (_state.value !is StartupState.Problem) return
        val appContext = context.applicationContext
        _state.value = StartupState.Opening
        scope.launch {
            LedgerDatabaseOpener(appContext).moveUnreadableDataAside(System.currentTimeMillis())
            started = false
            start(appContext)
        }
    }
}
