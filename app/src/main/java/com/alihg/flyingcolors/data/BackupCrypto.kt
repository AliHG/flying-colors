package com.alihg.flyingcolors.data

import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Password-protected backup container. Pure JVM code (unit-tested in BackupCryptoTest).
 *
 * Layout (all big-endian):
 *   magic "FCBK" | format version (1 byte) | PBKDF2 iterations (int) | salt (16) | GCM IV (12) | ciphertext+tag
 *
 * - Key: PBKDF2-HMAC-SHA256(password, salt, iterations) -> 256-bit AES key.
 * - Cipher: AES-256-GCM. The whole header is authenticated as associated data, so changing any byte
 *   (including the iteration count) makes decryption fail instead of silently producing garbage.
 * - Independent of the phone's Keystore, so a backup can be restored on a new phone with just the password.
 */
object BackupCrypto {
    private val MAGIC = byteArrayOf('F'.code.toByte(), 'C'.code.toByte(), 'B'.code.toByte(), 'K'.code.toByte())
    private const val FORMAT_VERSION: Byte = 1
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128
    private const val HEADER_BYTES = 4 + 1 + 4 + SALT_BYTES + IV_BYTES

    /** OWASP-recommended order of magnitude for PBKDF2-HMAC-SHA256; about a second on a phone. */
    const val DEFAULT_ITERATIONS = 310_000
    private const val MIN_ITERATIONS = 100_000
    private const val MAX_ITERATIONS = 10_000_000

    const val MIN_PASSWORD_LENGTH = 8

    class NotABackupException : Exception("This file isn't a Flying Colors backup.")
    class UnsupportedBackupException(version: Int) :
        Exception("This backup was made by a newer version of Flying Colors (format $version). Update the app first.")
    class WrongPasswordException : Exception("Wrong password, or the backup file is damaged.")

    fun encrypt(plaintext: ByteArray, password: CharArray, iterations: Int = DEFAULT_ITERATIONS): ByteArray {
        require(password.size >= MIN_PASSWORD_LENGTH) { "Backup password must be at least $MIN_PASSWORD_LENGTH characters." }
        val random = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val header = ByteBuffer.allocate(HEADER_BYTES)
            .put(MAGIC).put(FORMAT_VERSION).putInt(iterations).put(salt).put(iv)
            .array()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, deriveKey(password, salt, iterations), GCMParameterSpec(TAG_BITS, iv))
            updateAAD(header)
        }
        return header + cipher.doFinal(plaintext)
    }

    fun decrypt(file: ByteArray, password: CharArray): ByteArray {
        if (file.size < HEADER_BYTES + TAG_BITS / 8 || !file.copyOfRange(0, 4).contentEquals(MAGIC)) {
            throw NotABackupException()
        }
        val buffer = ByteBuffer.wrap(file)
        buffer.position(4)
        val version = buffer.get().toInt()
        if (version != FORMAT_VERSION.toInt()) throw UnsupportedBackupException(version)
        val iterations = buffer.int
        if (iterations !in MIN_ITERATIONS..MAX_ITERATIONS) throw NotABackupException()
        val salt = ByteArray(SALT_BYTES).also { buffer.get(it) }
        val iv = ByteArray(IV_BYTES).also { buffer.get(it) }
        val header = file.copyOfRange(0, HEADER_BYTES)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, deriveKey(password, salt, iterations), GCMParameterSpec(TAG_BITS, iv))
            updateAAD(header)
        }
        return try {
            cipher.doFinal(file, HEADER_BYTES, file.size - HEADER_BYTES)
        } catch (e: AEADBadTagException) {
            throw WrongPasswordException()
        }
    }

    private fun deriveKey(password: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(password, salt, iterations, 256)
        try {
            val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            return SecretKeySpec(bytes, "AES")
        } finally {
            spec.clearPassword()
        }
    }
}
