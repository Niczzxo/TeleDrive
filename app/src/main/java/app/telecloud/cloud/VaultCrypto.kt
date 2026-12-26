package app.telecloud.cloud

import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Private Vault encryption core. Pure JVM (java.* / javax.crypto only, no
 * Android types) so it is unit-testable off device.
 *
 * Envelope design:
 * - A random 256-bit Vault Master Key (VMK) encrypts every vault file.
 * - The VMK is wrapped (AES-256-GCM) with a key-encryption key derived from
 *   the Vault PIN via PBKDF2-HmacSHA256, 600,000 iterations, a per-vault
 *   random 16-byte salt and a 256-bit output. A wrong PIN fails the GCM
 *   authentication tag on unwrap, so it cannot open the vault.
 * - Changing the PIN re-wraps the same VMK under the new PIN; file contents
 *   are not re-encrypted and stay readable.
 *
 * Encrypted file format (all integers big-endian):
 *   header:  magic "TCV1" (4) | version 1 (1) | random nonce prefix (8)
 *   records: flags (1, bit 0 = final chunk) | ciphertext length (4) | ciphertext
 * The plaintext stream is: name length (2) | display name UTF-8 | file bytes,
 * split into 64 KiB chunks. Each chunk uses AES-256-GCM with the VMK, a
 * 12-byte IV of nonce prefix + chunk index, a 128-bit tag, and AAD binding
 * the header, chunk index and final flag. That makes reordering, splicing
 * chunks between files, truncation and any bit flip fail authentication.
 * On disk a vault file has a random name; the real display name exists only
 * inside the encrypted first chunk.
 */
object VaultCrypto {

    const val PBKDF2_ITERATIONS = 600_000
    const val SALT_BYTES = 16
    const val VAULT_KEY_BYTES = 32
    const val IV_BYTES = 12
    const val NONCE_PREFIX_BYTES = 8
    const val TAG_BITS = 128
    const val CHUNK_BYTES = 64 * 1024
    const val MAX_NAME_BYTES = 512
    const val ENCRYPTED_EXTENSION = "tcv"

    private const val FORMAT_VERSION = 1
    private const val HEADER_BYTES = 4 + 1 + NONCE_PREFIX_BYTES
    private const val RECORD_HEADER_BYTES = 1 + 4
    private const val TAG_BYTES = TAG_BITS / 8
    private val MAGIC = byteArrayOf('T'.code.toByte(), 'C'.code.toByte(), 'V'.code.toByte(), '1'.code.toByte())
    private val WRAP_AAD = "telecloud-vault-vmk-v1".toByteArray(Charsets.UTF_8)
    private val random = SecureRandom()

    data class HeaderInfo(val displayName: String, val headerPlainBytes: Int)

    fun wipe(vararg arrays: ByteArray?) {
        arrays.forEach { it?.fill(0) }
    }

    fun newSalt(): ByteArray = ByteArray(SALT_BYTES).also { random.nextBytes(it) }

    fun newVaultKey(): ByteArray = ByteArray(VAULT_KEY_BYTES).also { random.nextBytes(it) }

    fun encodeBase64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    fun decodeBase64(text: String): ByteArray = Base64.getDecoder().decode(text)

    /** Derives the 256-bit key-encryption key from the PIN. Caller wipes the result. */
    fun deriveKek(pin: CharArray, salt: ByteArray, iterations: Int = PBKDF2_ITERATIONS): ByteArray {
        require(iterations > 0) { "iterations must be positive" }
        val spec = PBEKeySpec(pin, salt, iterations, VAULT_KEY_BYTES * 8)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec).encoded
                ?: throw IOException("Key derivation returned no key")
        } finally {
            spec.clearPassword()
        }
    }

    /** Returns IV (12) + wrapped VMK ciphertext. */
    fun wrapVaultKey(
        vaultKey: ByteArray,
        pin: CharArray,
        salt: ByteArray,
        iterations: Int = PBKDF2_ITERATIONS
    ): ByteArray {
        require(vaultKey.size == VAULT_KEY_BYTES) { "vault key must be 256-bit" }
        val kek = deriveKek(pin, salt, iterations)
        try {
            val iv = ByteArray(IV_BYTES).also { random.nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(kek, "AES"),
                GCMParameterSpec(TAG_BITS, iv)
            )
            cipher.updateAAD(WRAP_AAD)
            return iv + cipher.doFinal(vaultKey)
        } finally {
            wipe(kek)
        }
    }

    /**
     * Unwraps the VMK. A wrong PIN throws [AEADBadTagException]; there is no
     * separate PIN hash to compare against.
     */
    fun unwrapVaultKey(
        wrapped: ByteArray,
        pin: CharArray,
        salt: ByteArray,
        iterations: Int = PBKDF2_ITERATIONS
    ): ByteArray {
        require(wrapped.size > IV_BYTES + TAG_BYTES) { "wrapped vault key is too short" }
        val kek = deriveKek(pin, salt, iterations)
        try {
            val iv = wrapped.copyOfRange(0, IV_BYTES)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(kek, "AES"),
                GCMParameterSpec(TAG_BITS, iv)
            )
            cipher.updateAAD(WRAP_AAD)
            val vaultKey = cipher.doFinal(wrapped.copyOfRange(IV_BYTES, wrapped.size))
            require(vaultKey.size == VAULT_KEY_BYTES) { "vault key must be 256-bit" }
            return vaultKey
        } finally {
            wipe(kek)
        }
    }

    /**
     * PIN change: unwraps the VMK with the old PIN and re-wraps it under the
     * new PIN and a fresh salt. Vault files are untouched.
     */
    fun rewrapVaultKey(
        wrapped: ByteArray,
        oldPin: CharArray,
        oldSalt: ByteArray,
        oldIterations: Int,
        newPin: CharArray,
        newSalt: ByteArray,
        newIterations: Int = PBKDF2_ITERATIONS
    ): ByteArray {
        val vaultKey = unwrapVaultKey(wrapped, oldPin, oldSalt, oldIterations)
        try {
            return wrapVaultKey(vaultKey, newPin, newSalt, newIterations)
        } finally {
            wipe(vaultKey)
        }
    }

    /**
     * Encrypts [input] to [output] under [vaultKey], embedding [displayName]
     * in the encrypted header. Neither stream is closed; [output] is flushed.
     */
    fun encryptStream(input: InputStream, output: OutputStream, vaultKey: ByteArray, displayName: String) {
        require(vaultKey.size == VAULT_KEY_BYTES) { "vault key must be 256-bit" }
        val nameBytes = truncateName(displayName).toByteArray(Charsets.UTF_8)
        val plainHeader = ByteArray(2 + nameBytes.size)
        plainHeader[0] = (nameBytes.size ushr 8).toByte()
        plainHeader[1] = nameBytes.size.toByte()
        nameBytes.copyInto(plainHeader, 2)

        val noncePrefix = ByteArray(NONCE_PREFIX_BYTES).also { random.nextBytes(it) }
        val header = MAGIC + byteArrayOf(FORMAT_VERSION.toByte()) + noncePrefix
        output.write(header)

        var headerOffset = 0
        fun readChunk(): ByteArray {
            val buffer = ByteArray(CHUNK_BYTES)
            var filled = 0
            if (headerOffset < plainHeader.size) {
                val take = minOf(plainHeader.size - headerOffset, CHUNK_BYTES)
                plainHeader.copyInto(buffer, 0, headerOffset, headerOffset + take)
                headerOffset += take
                filled = take
            }
            while (filled < CHUNK_BYTES) {
                val read = input.read(buffer, filled, CHUNK_BYTES - filled)
                if (read < 0) break
                filled += read
            }
            return if (filled == CHUNK_BYTES) buffer else buffer.copyOf(filled)
        }

        var index = 0
        var current = readChunk()
        while (true) {
            check(index >= 0) { "vault file has too many chunks" }
            val next = if (current.size < CHUNK_BYTES) ByteArray(0) else readChunk()
            val isFinal = next.isEmpty()
            val cipher = chunkCipher(Cipher.ENCRYPT_MODE, vaultKey, header, noncePrefix, index, isFinal)
            val ciphertext = cipher.doFinal(current)
            output.write(if (isFinal) 1 else 0)
            output.write(intBytes(ciphertext.size))
            output.write(ciphertext)
            if (isFinal) break
            current = next
            index++
        }
        output.flush()
    }

    /**
     * Decrypts a vault stream to [output] and returns the display name.
     * Throws [AEADBadTagException] on tampering or a wrong key and
     * [IOException] on truncation or trailing data. Neither stream is closed.
     */
    fun decryptStream(input: InputStream, output: OutputStream, vaultKey: ByteArray): String {
        require(vaultKey.size == VAULT_KEY_BYTES) { "vault key must be 256-bit" }
        val header = readExactly(input, HEADER_BYTES)
        val noncePrefix = parseHeader(header)
        var index = 0
        var displayName: String? = null
        while (true) {
            val flags = input.read()
            if (flags < 0) throw EOFException("Vault file ended before its final chunk")
            val isFinal = flags and 1 == 1
            if (flags and 0xFE != 0) throw IOException("Vault file has unknown chunk flags")
            val lengthBytes = readExactly(input, 4)
            val ciphertextLength = intFrom(lengthBytes)
            if (ciphertextLength <= TAG_BYTES || ciphertextLength > CHUNK_BYTES + TAG_BYTES) {
                throw IOException("Vault file has an invalid chunk length")
            }
            if (!isFinal && ciphertextLength != CHUNK_BYTES + TAG_BYTES) {
                throw IOException("Vault file has a short non-final chunk")
            }
            val ciphertext = readExactly(input, ciphertextLength)
            val cipher = chunkCipher(Cipher.DECRYPT_MODE, vaultKey, header, noncePrefix, index, isFinal)
            val plain = cipher.doFinal(ciphertext)
            if (index == 0) {
                val info = parsePlainHeader(plain)
                displayName = info.displayName
                output.write(plain, info.headerPlainBytes, plain.size - info.headerPlainBytes)
            } else {
                output.write(plain)
            }
            if (isFinal) {
                if (input.read() >= 0) throw IOException("Vault file has trailing data")
                output.flush()
                return displayName ?: throw IOException("Vault file has no header")
            }
            index++
            check(index >= 0) { "vault file has too many chunks" }
        }
    }

    /** Reads only the first chunk to recover the display name for listing. */
    fun readHeaderInfo(input: InputStream, vaultKey: ByteArray): HeaderInfo {
        require(vaultKey.size == VAULT_KEY_BYTES) { "vault key must be 256-bit" }
        val header = readExactly(input, HEADER_BYTES)
        val noncePrefix = parseHeader(header)
        val flags = input.read()
        if (flags < 0) throw EOFException("Vault file ended before its first chunk")
        if (flags and 0xFE != 0) throw IOException("Vault file has unknown chunk flags")
        val ciphertextLength = intFrom(readExactly(input, 4))
        if (ciphertextLength <= TAG_BYTES || ciphertextLength > CHUNK_BYTES + TAG_BYTES) {
            throw IOException("Vault file has an invalid chunk length")
        }
        val ciphertext = readExactly(input, ciphertextLength)
        val cipher = chunkCipher(
            Cipher.DECRYPT_MODE, vaultKey, header, noncePrefix, 0, flags and 1 == 1
        )
        return parsePlainHeader(cipher.doFinal(ciphertext))
    }

    /** Plaintext file size, from the record lengths, without decrypting the body. */
    fun plainSize(file: File, headerPlainBytes: Int): Long {
        RandomAccessFile(file, "r").use { raf ->
            if (raf.length() < HEADER_BYTES + RECORD_HEADER_BYTES) {
                throw IOException("Vault file is too short")
            }
            raf.seek(HEADER_BYTES.toLong())
            var plainStreamBytes = 0L
            while (true) {
                val flags = raf.read()
                if (flags < 0) throw EOFException("Vault file ended before its final chunk")
                val lengthBytes = ByteArray(4)
                raf.readFully(lengthBytes)
                val ciphertextLength = intFrom(lengthBytes)
                if (ciphertextLength <= TAG_BYTES || ciphertextLength > CHUNK_BYTES + TAG_BYTES) {
                    throw IOException("Vault file has an invalid chunk length")
                }
                plainStreamBytes += ciphertextLength - TAG_BYTES
                raf.seek(raf.filePointer + ciphertextLength)
                if (flags and 1 == 1) break
            }
            val size = plainStreamBytes - headerPlainBytes
            if (size < 0) throw IOException("Vault file header is larger than its contents")
            return size
        }
    }

    fun isEncryptedFile(file: File): Boolean {
        if (!file.isFile || file.length() < HEADER_BYTES) return false
        return try {
            file.inputStream().use { input ->
                val header = ByteArray(HEADER_BYTES)
                var filled = 0
                while (filled < HEADER_BYTES) {
                    val read = input.read(header, filled, HEADER_BYTES - filled)
                    if (read < 0) return false
                    filled += read
                }
                parseHeader(header)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Migration step for one legacy plaintext file: encrypts it into
     * [vaultDir] under a random name, decrypts the result back and compares
     * SHA-256 with the original, and only then deletes the plaintext. On any
     * failure the plaintext is left untouched and the partial output removed.
     */
    fun encryptFileInPlace(plainFile: File, vaultDir: File, vaultKey: ByteArray): File {
        vaultDir.mkdirs()
        val temp = File(vaultDir, "${UUID.randomUUID()}.$ENCRYPTED_EXTENSION.tmp")
        val destination = File(vaultDir, "${UUID.randomUUID()}.$ENCRYPTED_EXTENSION")
        try {
            val plainHash = sha256(plainFile)
            plainFile.inputStream().buffered().use { input ->
                temp.outputStream().buffered().use { output ->
                    encryptStream(input, output, vaultKey, plainFile.name)
                }
            }
            val verifyDigest = MessageDigest.getInstance("SHA-256")
            temp.inputStream().buffered().use { input ->
                val sink = object : OutputStream() {
                    override fun write(b: Int) = verifyDigest.update(b.toByte())
                    override fun write(b: ByteArray, off: Int, len: Int) =
                        verifyDigest.update(b, off, len)
                }
                decryptStream(input, sink, vaultKey)
            }
            if (!MessageDigest.isEqual(plainHash, verifyDigest.digest())) {
                throw IOException("Encrypted vault file did not verify against the original")
            }
            if (!temp.renameTo(destination)) {
                throw IOException("Could not move the encrypted vault file into place")
            }
            if (!plainFile.delete()) {
                destination.delete()
                throw IOException("Could not remove the plaintext vault file after encrypting it")
            }
            return destination
        } catch (e: Exception) {
            temp.delete()
            throw e
        }
    }

    /** Decrypts [encryptedFile] to [destination]; removes a partial destination on failure. */
    fun decryptToFile(encryptedFile: File, destination: File, vaultKey: ByteArray): String {
        destination.parentFile?.mkdirs()
        try {
            return encryptedFile.inputStream().buffered().use { input ->
                destination.outputStream().buffered().use { output ->
                    decryptStream(input, output, vaultKey)
                }
            }
        } catch (e: Exception) {
            destination.delete()
            throw e
        }
    }

    private fun chunkCipher(
        mode: Int,
        vaultKey: ByteArray,
        header: ByteArray,
        noncePrefix: ByteArray,
        index: Int,
        isFinal: Boolean
    ): Cipher {
        val iv = noncePrefix + intBytes(index)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(mode, SecretKeySpec(vaultKey, "AES"), GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(header + intBytes(index) + byteArrayOf(if (isFinal) 1 else 0))
        return cipher
    }

    private fun parseHeader(header: ByteArray): ByteArray {
        if (header.size != HEADER_BYTES ||
            !header.copyOfRange(0, 4).contentEquals(MAGIC) ||
            header[4].toInt() != FORMAT_VERSION
        ) {
            throw IOException("Not a TeleCloud vault file")
        }
        return header.copyOfRange(5, HEADER_BYTES)
    }

    private fun parsePlainHeader(plain: ByteArray): HeaderInfo {
        if (plain.size < 2) throw IOException("Vault file header is missing")
        val nameLength = ((plain[0].toInt() and 0xFF) shl 8) or (plain[1].toInt() and 0xFF)
        if (nameLength == 0 || nameLength > MAX_NAME_BYTES || 2 + nameLength > plain.size) {
            throw IOException("Vault file header has an invalid name")
        }
        val name = String(plain, 2, nameLength, Charsets.UTF_8)
        return HeaderInfo(name, 2 + nameLength)
    }

    private fun truncateName(displayName: String): String {
        var name = displayName.substringAfterLast('/').substringAfterLast('\\').trim()
        if (name.isBlank()) name = "vault_file"
        while (name.toByteArray(Charsets.UTF_8).size > MAX_NAME_BYTES) {
            name = name.dropLast(1)
        }
        return name
    }

    private fun readExactly(input: InputStream, count: Int): ByteArray {
        val buffer = ByteArray(count)
        var filled = 0
        while (filled < count) {
            val read = input.read(buffer, filled, count - filled)
            if (read < 0) throw EOFException("Vault file ended unexpectedly")
            filled += read
        }
        return buffer
    }

    private fun sha256(file: File): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest()
    }

    private fun intBytes(value: Int): ByteArray = byteArrayOf(
        (value ushr 24).toByte(),
        (value ushr 16).toByte(),
        (value ushr 8).toByte(),
        value.toByte()
    )

    private fun intFrom(bytes: ByteArray): Int =
        ((bytes[0].toInt() and 0xFF) shl 24) or
            ((bytes[1].toInt() and 0xFF) shl 16) or
            ((bytes[2].toInt() and 0xFF) shl 8) or
            (bytes[3].toInt() and 0xFF)
}
