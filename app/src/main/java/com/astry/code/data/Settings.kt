package com.astry.code.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts API keys with an AES key that never leaves the Android Keystore. */
open class Vault {
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build(),
            )
            generateKey()
        }
    }

    open fun seal(s: String): String {
        val c = Cipher.getInstance(T).apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(c.iv + c.doFinal(s.toByteArray()), Base64.NO_WRAP)
    }

    /** Null when the value can't be decrypted (for example after the Keystore was reset). */
    open fun open(s: String): String? = runCatching {
        val b = Base64.decode(s, Base64.NO_WRAP)
        val c = Cipher.getInstance(T).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12)) }
        String(c.doFinal(b, 12, b.size - 12))
    }.getOrNull()

    private companion object { const val ALIAS = "astry_api_keys"; const val T = "AES/GCM/NoPadding" }
}

class Settings(ctx: Context, private val vault: Vault = Vault()) {
    private val p = ctx.getSharedPreferences("astry", Context.MODE_PRIVATE)
    private fun s(k: String, d: String = "") = p.getString(k, d) ?: d
    private fun put(k: String, v: String) = p.edit().putString(k, v).apply()

    var providerId get() = s("provider", "astry"); set(v) = put("provider", v)
    var customUrl get() = s("customUrl"); set(v) = put("customUrl", v)
    /** Overrides the server address the app was built with. */
    var astryUrl get() = s("astryUrl"); set(v) = put("astryUrl", v)
    val device: String get() = s("device").ifEmpty { java.util.UUID.randomUUID().toString().also { put("device", it) } }
    var systemPrompt get() = s("systemPrompt"); set(v) = put("systemPrompt", v)
    var userName get() = s("userName"); set(v) = put("userName", v)
    var instructions get() = s("instructions"); set(v) = put("instructions", v)
    /** 0 = provider default, 1 = medium, 2 = high. */
    var textScale get() = p.getFloat("textScale", 1f); set(v) = p.edit().putFloat("textScale", v).apply()
    var effort get() = p.getInt("effort", 0); set(v) = p.edit().putInt("effort", v).apply()
    /** When on, the assistant edits files and opens web pages without asking. Deleting always asks. */
    var autonomous get() = p.getBoolean("autonomous", false); set(v) = p.edit().putBoolean("autonomous", v).apply()

    /** When on, a free model finishes the turn if the chosen one is out of quota or down. */
    var backup get() = p.getBoolean("backup", true); set(v) = p.edit().putBoolean("backup", v).apply()

    /** When off, agents work in the cloud only and are not even told about the phone file tools. */
    var phoneFiles get() = p.getBoolean("phoneFiles", false); set(v) = p.edit().putBoolean("phoneFiles", v).apply()
    /** Agents saved before 1.2 don't list the cloud tools; they are given them once. */
    var reviewAdded get() = p.getBoolean("reviewAdded", false); set(v) = p.edit().putBoolean("reviewAdded", v).apply()
    var cloudAdded get() = p.getBoolean("cloudAdded", false); set(v) = p.edit().putBoolean("cloudAdded", v).apply()

    fun model(provider: String) = s("model_$provider", when (provider) { "astry" -> com.astry.code.llm.ASTRY_MODEL; "caesar" -> com.astry.code.llm.CAESAR; else -> "" })
    fun setModel(provider: String, m: String) = put("model_$provider", m)
    fun key(provider: String): String = s("key_$provider").let { if (it.isEmpty()) "" else vault.open(it).orEmpty() }
    fun hasKey(provider: String) = s("key_$provider").isNotEmpty()
    fun setKey(provider: String, k: String) = put("key_$provider", if (k.isEmpty()) "" else vault.seal(k))

    var connections: List<com.astry.code.agent.Connection>
        get() = runCatching { org.json.JSONArray(s("connections")).objects().map(com.astry.code.agent.Connection::parse) }.getOrDefault(emptyList())
        set(v) = put("connections", org.json.JSONArray(v.map { it.json() }).toString())

    var roots: List<String>
        get() = s("roots").split('\n').filter { it.isNotEmpty() }
        set(v) = put("roots", v.joinToString("\n"))
}
