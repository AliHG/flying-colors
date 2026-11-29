package com.alihg.flyingcolors.data

import android.content.Context
import androidx.room.Database
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.security.SecureRandom
import java.util.Base64
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

@Database(
    entities = [AccountEntity::class, LedgerEntryEntity::class, AuditEventEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class LedgerDatabase : RoomDatabase() {
    abstract fun ledgerDao(): LedgerDao
}

class LedgerDatabaseFactory(private val context: Context) {
    fun create(): LedgerDatabase {
        System.loadLibrary("sqlcipher")
        val passphrase = databasePassphrase()
        return Room.databaseBuilder(context, LedgerDatabase::class.java, "flying-colors-ledger.db")
            .openHelperFactory(SupportOpenHelperFactory(passphrase))
            .build()
    }

    private fun databasePassphrase(): ByteArray {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        val preferences = EncryptedSharedPreferences.create(
            context,
            "ledger_key_material",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
        val existing = preferences.getString("database_passphrase", null)
        if (existing != null) return Base64.getDecoder().decode(existing)

        return ByteArray(32).also { bytes ->
            SecureRandom().nextBytes(bytes)
            preferences.edit().putString("database_passphrase", Base64.getEncoder().encodeToString(bytes)).commit()
        }
    }
}

@Dao
interface LedgerDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAccount(account: AccountEntity)

    @Query("SELECT * FROM accounts ORDER BY name")
    suspend fun accounts(): List<AccountEntity>

    @Query("SELECT currencyCode FROM accounts WHERE id = :accountId")
    suspend fun accountCurrency(accountId: String): String?

    @Query("SELECT COUNT(*) FROM accounts")
    suspend fun accountCount(): Int

    @Query("SELECT * FROM accounts ORDER BY name")
    fun observeAccounts(): kotlinx.coroutines.flow.Flow<List<AccountEntity>>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertEntry(entry: LedgerEntryEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAuditEvent(event: AuditEventEntity)

    @Query("UPDATE accounts SET balanceMinor = balanceMinor + :deltaMinor, updatedAtEpochMs = :updatedAtEpochMs WHERE id = :accountId")
    suspend fun applyBalanceDelta(accountId: String, deltaMinor: Long, updatedAtEpochMs: Long): Int
}
