package com.alihg.flyingcolors.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Test

class BackupCryptoTest {
    private val password = "correct horse battery".toCharArray()
    private val data = "ledger contents ✓ €£¥".toByteArray()
    private val fast = 100_000 // minimum allowed; keeps tests quick

    @Test fun roundTrip() {
        val file = BackupCrypto.encrypt(data, password, fast)
        assertArrayEquals(data, BackupCrypto.decrypt(file, password))
    }

    @Test fun plaintextIsNotVisibleInFile() {
        val file = BackupCrypto.encrypt(data, password, fast)
        assertFalse(String(file, Charsets.ISO_8859_1).contains("ledger contents"))
    }

    @Test fun sameInputEncryptsDifferentlyEachTime() {
        val a = BackupCrypto.encrypt(data, password, fast)
        val b = BackupCrypto.encrypt(data, password, fast)
        assertFalse(a.contentEquals(b)) // fresh salt and IV
    }

    @Test fun wrongPasswordIsRejected() {
        val file = BackupCrypto.encrypt(data, password, fast)
        expect<BackupCrypto.WrongPasswordException> { BackupCrypto.decrypt(file, "wrong password!".toCharArray()) }
    }

    @Test fun anyTamperingIsDetected() {
        val file = BackupCrypto.encrypt(data, password, fast)
        // Flip a byte in the header (iteration count), the salt, and the ciphertext.
        for (index in listOf(6, 12, file.size - 1)) {
            val tampered = file.copyOf().also { it[index] = (it[index].toInt() xor 1).toByte() }
            try {
                BackupCrypto.decrypt(tampered, password)
                fail("Tampering at byte $index was not detected")
            } catch (expected: Exception) {
            }
        }
    }

    @Test fun otherFilesAreNotBackups() {
        expect<BackupCrypto.NotABackupException> { BackupCrypto.decrypt("hello".toByteArray(), password) }
        expect<BackupCrypto.NotABackupException> { BackupCrypto.decrypt(ByteArray(200), password) }
    }

    @Test fun newerFormatIsReportedClearly() {
        val file = BackupCrypto.encrypt(data, password, fast).also { it[4] = 9 }
        expect<BackupCrypto.UnsupportedBackupException> { BackupCrypto.decrypt(file, password) }
    }

    @Test fun shortPasswordIsRefused() {
        expect<IllegalArgumentException> { BackupCrypto.encrypt(data, "short".toCharArray(), fast) }
    }

    private inline fun <reified T : Throwable> expect(block: () -> Unit) {
        try {
            block()
            fail("Expected ${T::class.simpleName}")
        } catch (e: Throwable) {
            if (e !is T) throw e
        }
    }
}
