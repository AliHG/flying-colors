package com.alihg.flyingcolors.data

import android.content.Context
import androidx.room.Room
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.File
import java.security.SecureRandom
import java.util.Base64

/** Outcome of reading the database key. */
sealed interface KeyResult {
    class Found(val passphrase: ByteArray) : KeyResult
    data object Missing : KeyResult
    /** The key store exists but couldn't be read (e.g. Android Keystore key lost after a device restore). */
    class Unreadable(val cause: Throwable) : KeyResult
}

/** Where the database passphrase lives. Swappable so tests can simulate key loss. */
interface DatabaseKeyStore {
    fun read(): KeyResult
    /** Creates and saves a new key. Only ever called when there is no database file. */
    fun create(): ByteArray
    /**
     * Switches to a brand-new key slot (new file and new Keystore alias) for a fresh database.
     * The old key file and Keystore key are left untouched, never deleted.
     */
    fun startNewKeySlot()
}

/** Outcome of opening the ledger at startup. The UI shows a recovery screen for anything but [Ready]. */
sealed interface OpenResult {
    class Ready(val database: LedgerDatabase) : OpenResult

    /** There is a database file but no key for it. A new key would never open it. */
    data object KeyMissing : OpenResult

    class KeyUnreadable(val cause: Throwable) : OpenResult

    /** A key was found but it doesn't decrypt the database file (or the file is damaged). */
    class CannotDecrypt(val cause: Throwable) : OpenResult
}

/**
 * Opens the encrypted ledger without ever crashing on, or silently replacing, a bad key.
 *
 * Safety rules:
 * - A new key is created only when no database file exists.
 * - The database is opened (and migrated) eagerly here, so a wrong key surfaces now, not as a crash later.
 * - Nothing is deleted. [moveUnreadableDataAside] renames files so they survive if the key ever comes back.
 */
class LedgerDatabaseOpener(
    private val context: Context,
    private val keyStore: DatabaseKeyStore = EncryptedPrefsKeyStore(context),
    private val databaseName: String = DATABASE_NAME,
) {
    fun open(): OpenResult {
        System.loadLibrary("sqlcipher")
        val passphrase = when (val key = keyStore.read()) {
            is KeyResult.Found -> key.passphrase
            is KeyResult.Unreadable -> return OpenResult.KeyUnreadable(key.cause)
            KeyResult.Missing -> {
                if (databaseFile().exists()) return OpenResult.KeyMissing
                keyStore.create()
            }
        }

        // Explicit migrations only. Never add fallbackToDestructiveMigration(): this is ledger data.
        val database = Room.databaseBuilder(context, LedgerDatabase::class.java, databaseName)
            .openHelperFactory(SupportOpenHelperFactory(passphrase))
            .addMigrations(*LEDGER_MIGRATIONS)
            .build()
        return try {
            database.openHelper.writableDatabase // forces decrypt + migrations now
            OpenResult.Ready(database)
        } catch (e: Exception) {
            database.close()
            // A failed migration is a bug, not a key problem: let it crash loudly rather than offer "start over".
            if (e is IllegalStateException && e.message?.contains("igration") == true) throw e
            OpenResult.CannotDecrypt(e)
        }
    }

    /**
     * Last resort after the user confirms: renames the unreadable database and key files with a
     * timestamp suffix and switches to a new key slot, so the next [open] starts an empty ledger.
     * Returns the renamed files.
     */
    fun moveUnreadableDataAside(nowEpochMs: Long): List<File> {
        val suffix = ".unreadable-$nowEpochMs"
        val moved = mutableListOf<File>()
        val db = databaseFile()
        listOf(db, File(db.path + "-wal"), File(db.path + "-shm"), File(db.path + "-journal"))
            .filter { it.exists() }
            .forEach { file ->
                val target = File(file.path + suffix)
                check(file.renameTo(target)) { "Couldn't move ${file.name} aside." }
                moved += target
            }
        keyStore.startNewKeySlot()
        return moved
    }

    fun databaseFile(): File = context.getDatabasePath(databaseName)

    companion object {
        const val DATABASE_NAME = "flying-colors-ledger.db"
    }
}

/**
 * The production key store: a random 32-byte passphrase in EncryptedSharedPreferences, protected by an
 * Android Keystore master key.
 *
 * Key slots: slot 0 uses the original file/alias names, so existing installs keep their key. "Start over"
 * moves to slot 1, 2, ... with new names, so a broken old key is never reused, overwritten or deleted.
 * The current slot number is the only thing kept in plain preferences (it isn't secret).
 */
class EncryptedPrefsKeyStore(private val context: Context) : DatabaseKeyStore {
    private val entry = "database_passphrase"
    private val meta = context.getSharedPreferences("ledger_key_slot", Context.MODE_PRIVATE)

    private val slot: Int get() = meta.getInt("slot", 0)
    private val prefsName: String get() = if (slot == 0) "ledger_key_material" else "ledger_key_material_$slot"
    private val masterAlias: String get() =
        if (slot == 0) MasterKey.DEFAULT_MASTER_KEY_ALIAS else "flying_colors_master_key_$slot"

    private fun prefs() = EncryptedSharedPreferences.create(
        context,
        prefsName,
        MasterKey.Builder(context, masterAlias).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )

    override fun read(): KeyResult = try {
        // Don't create the encrypted prefs file just to discover it's missing.
        if (!prefsFile().exists()) {
            KeyResult.Missing
        } else {
            val stored = prefs().getString(entry, null)
            if (stored == null) KeyResult.Missing else KeyResult.Found(Base64.getDecoder().decode(stored))
        }
    } catch (e: Exception) {
        KeyResult.Unreadable(e)
    }

    override fun create(): ByteArray {
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val saved = prefs().edit().putString(entry, Base64.getEncoder().encodeToString(bytes)).commit()
        check(saved) { "Couldn't save the database key." }
        return bytes
    }

    override fun startNewKeySlot() {
        check(meta.edit().putInt("slot", slot + 1).commit()) { "Couldn't switch to a new key." }
    }

    private fun prefsFile() = File(context.applicationInfo.dataDir, "shared_prefs/$prefsName.xml")
}
