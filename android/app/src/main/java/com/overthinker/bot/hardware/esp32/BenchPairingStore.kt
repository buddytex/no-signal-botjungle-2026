package com.overthinker.bot.hardware.esp32

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class BenchPairing(val address: String, val deviceId: String, val token: String)

internal interface BenchPairingStore {
    fun load(): BenchPairing?
    fun save(pairing: BenchPairing)
    fun forget()
}

internal class KeystoreBenchPairingStore(context: Context) : BenchPairingStore {
    private val file = AtomicFile(File(context.noBackupFilesDir, "esp32-pairing"))
    private val alias = "overthinker.esp32.pairing.v1"
    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    @Synchronized
    override fun load(): BenchPairing? {
        val encrypted = try {
            file.readFully()
        } catch (_: FileNotFoundException) {
            return null
        }
        require(encrypted.size in 29..4096 && encrypted[0] == 1.toByte())
        val key = keyStore().getKey(alias, null) as? SecretKey ?: error("Pairing key unavailable")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, encrypted, 1, 12))
        val record = JSONObject(String(cipher.doFinal(encrypted, 13, encrypted.size - 13), Charsets.UTF_8))
        return BenchPairing(record.getString("address"), record.getString("device_id"), record.getString("token"))
    }

    @Synchronized
    override fun save(pairing: BenchPairing) {
        val store = keyStore()
        val key = store.getKey(alias, null) as? SecretKey ?: KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore"
        ).apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
        }.generateKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        check(cipher.iv.size == 12)
        val record = JSONObject().put("address", pairing.address).put("device_id", pairing.deviceId)
            .put("token", pairing.token).toString().toByteArray()
        val stream = file.startWrite()
        try {
            stream.write(byteArrayOf(1) + cipher.iv + cipher.doFinal(record))
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    @Synchronized
    override fun forget() {
        file.delete()
        keyStore().deleteEntry(alias)
    }
}
