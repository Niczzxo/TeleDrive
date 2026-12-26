package app.telecloud.cloud

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import javax.crypto.AEADBadTagException

class VaultCryptoTest {

    // Low iteration count keeps the suite fast; production uses
    // VaultCrypto.PBKDF2_ITERATIONS, asserted separately below.
    private val testIterations = 10_000

    private fun encryptBytes(plain: ByteArray, vaultKey: ByteArray, name: String): ByteArray {
        val out = ByteArrayOutputStream()
        VaultCrypto.encryptStream(ByteArrayInputStream(plain), out, vaultKey, name)
        return out.toByteArray()
    }

    private fun decryptBytes(encrypted: ByteArray, vaultKey: ByteArray): Pair<String, ByteArray> {
        val out = ByteArrayOutputStream()
        val name = VaultCrypto.decryptStream(ByteArrayInputStream(encrypted), out, vaultKey)
        return name to out.toByteArray()
    }

    @Test
    fun productionKdfParametersAreStrong() {
        assertEquals(600_000, VaultCrypto.PBKDF2_ITERATIONS)
        assertEquals(16, VaultCrypto.SALT_BYTES)
        assertEquals(32, VaultCrypto.VAULT_KEY_BYTES)
    }

    @Test
    fun encryptDecryptRoundTrip() {
        val vaultKey = VaultCrypto.newVaultKey()
        val plain = "Private vault contents".toByteArray(Charsets.UTF_8)
        val encrypted = encryptBytes(plain, vaultKey, "notes.txt")
        assertFalse(encrypted.contentEquals(plain))
        val (name, decrypted) = decryptBytes(encrypted, vaultKey)
        assertEquals("notes.txt", name)
        assertArrayEquals(plain, decrypted)
    }

    @Test
    fun emptyAndMultiChunkFilesRoundTrip() {
        val vaultKey = VaultCrypto.newVaultKey()
        val empty = encryptBytes(ByteArray(0), vaultKey, "empty.bin")
        assertArrayEquals(ByteArray(0), decryptBytes(empty, vaultKey).second)

        val large = ByteArray(VaultCrypto.CHUNK_BYTES * 2 + 12345) { (it * 31 % 251).toByte() }
        val encrypted = encryptBytes(large, vaultKey, "video.mp4")
        val (name, decrypted) = decryptBytes(encrypted, vaultKey)
        assertEquals("video.mp4", name)
        assertArrayEquals(large, decrypted)
    }

    @Test
    fun sameFileEncryptsDifferentlyEachTime() {
        val vaultKey = VaultCrypto.newVaultKey()
        val plain = ByteArray(4096) { 7 }
        val first = encryptBytes(plain, vaultKey, "a.bin")
        val second = encryptBytes(plain, vaultKey, "a.bin")
        assertFalse(first.contentEquals(second))
    }

    @Test
    fun correctPinUnwrapsAndWrongPinFails() {
        val vaultKey = VaultCrypto.newVaultKey()
        val salt = VaultCrypto.newSalt()
        val wrapped = VaultCrypto.wrapVaultKey(
            vaultKey, "1234".toCharArray(), salt, testIterations
        )
        val unwrapped = VaultCrypto.unwrapVaultKey(
            wrapped, "1234".toCharArray(), salt, testIterations
        )
        assertArrayEquals(vaultKey, unwrapped)

        try {
            VaultCrypto.unwrapVaultKey(wrapped, "9999".toCharArray(), salt, testIterations)
            fail("Wrong PIN must not unwrap the vault key")
        } catch (expected: AEADBadTagException) {
            // Locked: GCM authentication failure.
        }
    }

    @Test
    fun pinChangeRewrapsAndFilesStillDecrypt() {
        val vaultKey = VaultCrypto.newVaultKey()
        val oldSalt = VaultCrypto.newSalt()
        val newSalt = VaultCrypto.newSalt()
        val wrapped = VaultCrypto.wrapVaultKey(
            vaultKey, "1234".toCharArray(), oldSalt, testIterations
        )
        val plain = "still readable after PIN change".toByteArray(Charsets.UTF_8)
        val encrypted = encryptBytes(plain, vaultKey, "keep.txt")

        val rewrapped = VaultCrypto.rewrapVaultKey(
            wrapped,
            "1234".toCharArray(), oldSalt, testIterations,
            "5678".toCharArray(), newSalt, testIterations
        )

        try {
            VaultCrypto.unwrapVaultKey(rewrapped, "1234".toCharArray(), newSalt, testIterations)
            fail("Old PIN must stop working after a PIN change")
        } catch (expected: AEADBadTagException) {
            // Expected.
        }
        val unwrapped = VaultCrypto.unwrapVaultKey(
            rewrapped, "5678".toCharArray(), newSalt, testIterations
        )
        assertArrayEquals(vaultKey, unwrapped)
        assertArrayEquals(plain, decryptBytes(encrypted, unwrapped).second)
    }

    @Test
    fun tamperedCiphertextFails() {
        val vaultKey = VaultCrypto.newVaultKey()
        val encrypted = encryptBytes(
            "do not tamper".toByteArray(Charsets.UTF_8), vaultKey, "secret.txt"
        )
        val tampered = encrypted.copyOf()
        tampered[tampered.lastIndex] = (tampered[tampered.lastIndex].toInt() xor 1).toByte()
        try {
            decryptBytes(tampered, vaultKey)
            fail("Tampered ciphertext must fail authentication")
        } catch (expected: AEADBadTagException) {
            // Expected.
        }
    }

    @Test
    fun tamperedFinalFlagAndTruncationFail() {
        val vaultKey = VaultCrypto.newVaultKey()
        val large = ByteArray(VaultCrypto.CHUNK_BYTES + 10) { 3 }
        val encrypted = encryptBytes(large, vaultKey, "big.bin")

        // Flip the first record final flag (byte right after the 13-byte header).
        val flagTampered = encrypted.copyOf()
        flagTampered[13] = 1
        try {
            decryptBytes(flagTampered, vaultKey)
            fail("A forged final flag must fail authentication")
        } catch (expected: Exception) {
            // AAD mismatch or trailing data; either way it stays locked.
        }

        try {
            decryptBytes(encrypted.copyOf(encrypted.size - 20), vaultKey)
            fail("A truncated vault file must not decrypt")
        } catch (expected: Exception) {
            // Expected.
        }
    }

    @Test
    fun wrongVaultKeyCannotDecryptFile() {
        val encrypted = encryptBytes(
            "locked".toByteArray(Charsets.UTF_8), VaultCrypto.newVaultKey(), "x.txt"
        )
        try {
            decryptBytes(encrypted, VaultCrypto.newVaultKey())
            fail("A different vault key must not decrypt the file")
        } catch (expected: AEADBadTagException) {
            // Expected.
        }
    }

    @Test
    fun headerInfoAndPlainSize() {
        val vaultKey = VaultCrypto.newVaultKey()
        val plain = ByteArray(100_000) { (it % 97).toByte() }
        val encrypted = encryptBytes(plain, vaultKey, "photo.jpg")
        val info = VaultCrypto.readHeaderInfo(ByteArrayInputStream(encrypted), vaultKey)
        assertEquals("photo.jpg", info.displayName)

        val dir = Files.createTempDirectory("vault-test").toFile()
        try {
            val file = File(dir, "random.tcv")
            file.writeBytes(encrypted)
            assertTrue(VaultCrypto.isEncryptedFile(file))
            assertEquals(plain.size.toLong(), VaultCrypto.plainSize(file, info.headerPlainBytes))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun migratePlainFileEncryptsVerifiesAndRemovesPlaintext() {
        val vaultKey = VaultCrypto.newVaultKey()
        val dir = Files.createTempDirectory("vault-migrate").toFile()
        try {
            val plainFile = File(dir, "passport.pdf")
            val plain = ByteArray(70_000) { (it * 13 % 241).toByte() }
            plainFile.writeBytes(plain)

            val encryptedFile = VaultCrypto.encryptFileInPlace(plainFile, dir, vaultKey)

            assertFalse(plainFile.exists())
            assertTrue(encryptedFile.exists())
            assertTrue(encryptedFile.name.endsWith(".tcv"))
            assertFalse(encryptedFile.name.contains("passport"))

            val restored = File(dir, "restored.bin")
            val name = VaultCrypto.decryptToFile(encryptedFile, restored, vaultKey)
            assertEquals("passport.pdf", name)
            assertArrayEquals(plain, restored.readBytes())
        } finally {
            dir.deleteRecursively()
        }
    }
}
