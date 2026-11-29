package com.alihg.flyingcolors

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/**
 * When the optional app lock asks again. Pure logic, unit-tested (AppLockPolicyTest).
 * Times are SystemClock.elapsedRealtime() values, which don't jump when the wall clock changes.
 */
object AppLockPolicy {
    /** How long the app may sit in the background before it locks again. */
    const val GRACE_MS = 30_000L

    /** Lock when returning from the background after the grace period (or if the clock looks wrong). */
    fun shouldLockOnReturn(enabled: Boolean, backgroundedAtMs: Long?, nowMs: Long): Boolean {
        if (!enabled || backgroundedAtMs == null) return false
        val away = nowMs - backgroundedAtMs
        return away < 0 || away >= GRACE_MS
    }
}

/**
 * Lock state for the whole process, so rotating the phone doesn't re-lock but killing the app does.
 * Starts locked; [MainActivity] unlocks immediately if the lock is turned off.
 */
object AppLockSession {
    var unlocked: Boolean = false
    var backgroundedAtMs: Long? = null

    /** True while the app has sent the user to system UI on purpose (e.g. the backup file picker). */
    var inSystemPicker: Boolean = false
}

/** Whether the app lock is on. Not secret, so plain preferences are fine. Off by default. */
class AppLockSettings(context: Context) {
    private val prefs = context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean("app_lock_enabled", false)
        set(value) {
            prefs.edit().putBoolean("app_lock_enabled", value).apply()
        }
}

/** Fingerprint/face if enrolled, otherwise the phone's PIN, pattern or password. */
const val LOCK_AUTHENTICATORS = BIOMETRIC_WEAK or DEVICE_CREDENTIAL

/** True when the phone has a screen lock (or biometrics) that can protect the app. */
fun canUseAppLock(context: Context): Boolean =
    BiometricManager.from(context).canAuthenticate(LOCK_AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS

/** Shows the system unlock prompt. [onResult] gets null on success, or a message to show. */
fun FragmentActivity.promptForUnlock(title: String, onResult: (error: String?) -> Unit) {
    val prompt = BiometricPrompt(
        this,
        ContextCompat.getMainExecutor(this),
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onResult(null)

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                val cancelled = errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                    errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                    errorCode == BiometricPrompt.ERROR_CANCELED
                onResult(if (cancelled) "" else errString.toString())
            }
            // onAuthenticationFailed = one bad fingerprint; the prompt stays open, so nothing to do.
        },
    )
    val info = BiometricPrompt.PromptInfo.Builder()
        .setTitle(title)
        .setAllowedAuthenticators(LOCK_AUTHENTICATORS)
        .build()
    prompt.authenticate(info)
}
