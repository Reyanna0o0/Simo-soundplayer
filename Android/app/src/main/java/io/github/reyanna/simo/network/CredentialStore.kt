package io.github.reyanna.simo.network

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Device-bound encrypted secrets, deliberately outside filesDir and every library backup. */
class CredentialStore(context: Context) : CredentialProvider {
    private val directory = File(context.noBackupFilesDir, "network-credentials-v1").apply { mkdirs() }
    private val keyAlias = "io.github.reyanna.simo.network.credentials.v1"

    @Synchronized
    fun put(reference: String, credential: NetworkCredential) {
        require(reference.isNotBlank() && reference.length <= 512)
        require(credential.username.length <= 4096 && credential.password.size <= 4096 && credential.domain.length <= 4096)
        val plain = ByteArrayOutputStream().use { out ->
            DataOutputStream(out).use { data -> data.writeUTF(credential.username); data.writeUTF(String(credential.password)); data.writeUTF(credential.domain) }
            out.toByteArray()
        }
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            cipher.updateAAD(reference.toByteArray(Charsets.UTF_8))
            val encrypted = cipher.doFinal(plain)
            val file = AtomicFile(file(reference))
            val stream = file.startWrite()
            try {
                DataOutputStream(stream).apply { writeInt(1); writeInt(cipher.iv.size); write(cipher.iv); writeInt(encrypted.size); write(encrypted); flush() }
                file.finishWrite(stream)
            } catch (failure: Throwable) { file.failWrite(stream); throw failure }
        } catch (_: Exception) { throw NetworkAccessException(NetworkFailure.AUTHENTICATION) }
        finally { plain.fill(0) }
    }

    @Synchronized
    override fun get(reference: String?): NetworkCredential? {
        if (reference == null) return null
        val file = file(reference)
        if (!file.exists() && !File(file.path + ".bak").exists()) return null
        var plain: ByteArray? = null
        try {
            val encrypted = AtomicFile(file).openRead().use { stream ->
                DataInputStream(stream).use { data ->
                    if (data.readInt() != 1) throw NetworkAccessException(NetworkFailure.AUTHENTICATION)
                    val ivSize = data.readInt()
                    if (ivSize != 12) throw NetworkAccessException(NetworkFailure.AUTHENTICATION)
                    val iv = ByteArray(ivSize).also(data::readFully)
                    val size = data.readInt()
                    if (size !in 16..65536) throw NetworkAccessException(NetworkFailure.AUTHENTICATION)
                    val bytes = ByteArray(size).also(data::readFully)
                    if (data.read() != -1) throw NetworkAccessException(NetworkFailure.AUTHENTICATION)
                    iv to bytes
                }
            }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, encrypted.first))
            cipher.updateAAD(reference.toByteArray(Charsets.UTF_8))
            plain = cipher.doFinal(encrypted.second)
            return DataInputStream(ByteArrayInputStream(plain)).use { data ->
                val username = data.readUTF()
                val password = data.readUTF().toCharArray()
                val domain = data.readUTF()
                try { NetworkCredential(username, password, domain) } finally { password.fill('\u0000') }
            }
        } catch (_: Exception) { throw NetworkAccessException(NetworkFailure.AUTHENTICATION) }
        finally { plain?.fill(0) }
    }

    @Synchronized
    fun remove(reference: String) {
        val stored = file(reference)
        AtomicFile(stored).delete()
        if (stored.exists() || File(stored.path + ".bak").exists()) throw NetworkAccessException(NetworkFailure.AUTHENTICATION)
    }

    private fun file(reference: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(reference.toByteArray(Charsets.UTF_8))
        return File(directory, digest.joinToString("") { "%02x".format(it) } + ".enc")
    }

    private fun key(): SecretKey = synchronized(KEY_LOCK) {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(keyAlias, null) as? SecretKey)?.let { return@synchronized it }
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).setRandomizedEncryptionRequired(true).build())
        }.generateKey()
    }

    companion object { private val KEY_LOCK = Any() }
}
