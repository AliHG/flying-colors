package com.alihg.flyingcolors.data

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Every schema change gets an explicit, tested migration (see LedgerMigrationTest).
 * The SQL must match the exported schema in app/schemas/ exactly, or Room refuses to open the DB.
 */
val LEDGER_MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8)

/**
 * v1 -> v2: adds categories, and gives every entry an explicit kind.
 * Existing entries keep their amounts, get kind from their sign, and stay uncategorized (NULL).
 * SQLite can't add a foreign key to an existing table, so ledger_entries is rebuilt and copied.
 */
object MIGRATION_1_2 : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `categories` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, " +
                "`kind` TEXT NOT NULL, `createdAtEpochMs` INTEGER NOT NULL, PRIMARY KEY(`id`))",
        )
        db.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_categories_kind_name` ON `categories` (`kind`, `name`)",
        )

        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `ledger_entries_new` (`id` TEXT NOT NULL, `accountId` TEXT NOT NULL, " +
                "`kind` TEXT NOT NULL, `amountMinor` INTEGER NOT NULL, `currencyCode` TEXT NOT NULL, " +
                "`categoryId` TEXT, `note` TEXT NOT NULL, `occurredAtEpochMs` INTEGER NOT NULL, " +
                "`createdAtEpochMs` INTEGER NOT NULL, PRIMARY KEY(`id`), " +
                "FOREIGN KEY(`accountId`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , " +
                "FOREIGN KEY(`categoryId`) REFERENCES `categories`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT )",
        )
        db.execSQL(
            "INSERT INTO `ledger_entries_new` (`id`, `accountId`, `kind`, `amountMinor`, `currencyCode`, " +
                "`categoryId`, `note`, `occurredAtEpochMs`, `createdAtEpochMs`) " +
                "SELECT `id`, `accountId`, CASE WHEN `amountMinor` > 0 THEN 'INCOME' ELSE 'EXPENSE' END, " +
                "`amountMinor`, `currencyCode`, NULL, `note`, `occurredAtEpochMs`, `createdAtEpochMs` " +
                "FROM `ledger_entries`",
        )
        db.execSQL("DROP TABLE `ledger_entries`")
        db.execSQL("ALTER TABLE `ledger_entries_new` RENAME TO `ledger_entries`")
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_ledger_entries_accountId` ON `ledger_entries` (`accountId`)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_ledger_entries_occurredAtEpochMs` ON `ledger_entries` (`occurredAtEpochMs`)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_ledger_entries_categoryId` ON `ledger_entries` (`categoryId`)",
        )
    }
}

/**
 * v2 -> v3: reversals. Adds a nullable self-reference from a reversal to the entry it cancels,
 * with a unique index so an entry can be reversed at most once. Existing rows get NULL (not reversals).
 */
object MIGRATION_2_3 : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "ALTER TABLE `ledger_entries` ADD COLUMN `reversesEntryId` TEXT " +
                "REFERENCES `ledger_entries`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT",
        )
        db.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_ledger_entries_reversesEntryId` " +
                "ON `ledger_entries` (`reversesEntryId`)",
        )
    }
}

/** v3 -> v4: per-account "also show in default currency" option. Existing accounts default to off. */
object MIGRATION_3_4 : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `accounts` ADD COLUMN `showInDefaultCurrency` INTEGER NOT NULL DEFAULT 0")
    }
}

/** v4 -> v5: manual exchange rates the user types in (used before downloaded rates). Starts empty. */
object MIGRATION_4_5 : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `manual_rates` (`baseCode` TEXT NOT NULL, `quoteCode` TEXT NOT NULL, " +
                "`rate` TEXT NOT NULL, `updatedAtEpochMs` INTEGER NOT NULL, PRIMARY KEY(`baseCode`, `quoteCode`))",
        )
    }
}

/**
 * v5 -> v6: transfers between accounts. Adds the link shared by the two sides of a transfer.
 * Existing entries aren't transfers (NULL). The new kinds TRANSFER_OUT/TRANSFER_IN need no schema change.
 */
object MIGRATION_5_6 : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `ledger_entries` ADD COLUMN `transferGroupId` TEXT")
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_ledger_entries_transferGroupId` ON `ledger_entries` (`transferGroupId`)",
        )
    }
}

/** v6 -> v7: the undo history for deleted and edited entries. Starts empty; existing data is untouched. */
object MIGRATION_6_7 : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `change_log` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`action` TEXT NOT NULL, `beforeJson` TEXT NOT NULL, `afterJson` TEXT NOT NULL, " +
                "`createdAtEpochMs` INTEGER NOT NULL, `undoneAtEpochMs` INTEGER)",
        )
    }
}

/**
 * v7 -> v8: a position, icon and colour for each account, and dividers in the account list. Existing
 * accounts are numbered by name, the order they were shown in, so nothing moves.
 */
object MIGRATION_7_8 : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `accounts` ADD COLUMN `sortOrder` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE `accounts` ADD COLUMN `iconKey` TEXT NOT NULL DEFAULT 'card'")
        db.execSQL("ALTER TABLE `accounts` ADD COLUMN `colorKey` TEXT NOT NULL DEFAULT 'blue'")
        db.execSQL(
            "UPDATE `accounts` SET `sortOrder` = (SELECT COUNT(*) FROM `accounts` AS a2 " +
                "WHERE a2.name < accounts.name OR (a2.name = accounts.name AND a2.id < accounts.id))",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `account_dividers` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, " +
                "`showSum` INTEGER NOT NULL, `sumCurrency` TEXT NOT NULL, `sortOrder` INTEGER NOT NULL, " +
                "`createdAtEpochMs` INTEGER NOT NULL, `updatedAtEpochMs` INTEGER NOT NULL, PRIMARY KEY(`id`))",
        )
    }
}
