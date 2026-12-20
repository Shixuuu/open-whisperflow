package org.openwhisperflow.app.models

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

interface TokenStore {
    fun getToken(): String?
    fun setToken(token: String)
    fun clearToken()
}

class InMemoryTokenStore(initialToken: String? = null) : TokenStore {
    @Volatile
    private var token: String? = initialToken?.trim()?.takeIf { it.isNotEmpty() }

    override fun getToken(): String? = token

    override fun setToken(token: String) {
        this.token = token.trim().takeIf { it.isNotEmpty() }
    }

    override fun clearToken() {
        token = null
    }
}

class EncryptedTokenStore(
    context: Context,
    prefsName: String = DEFAULT_PREFS_NAME,
) : TokenStore {
    private val prefs: SharedPreferences = createPreferences(context.applicationContext, prefsName)

    override fun getToken(): String? =
        prefs.getString(KEY_HF_TOKEN, null)?.trim()?.takeIf { it.isNotEmpty() }

    override fun setToken(token: String) {
        val normalized = token.trim()
        if (normalized.isEmpty()) {
            clearToken()
        } else {
            prefs.edit().putString(KEY_HF_TOKEN, normalized).apply()
        }
    }

    override fun clearToken() {
        prefs.edit().remove(KEY_HF_TOKEN).apply()
    }

    private fun createPreferences(context: Context, prefsName: String): SharedPreferences =
        runCatching {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context,
                prefsName,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        }.getOrElse {
            context.getSharedPreferences("${prefsName}_fallback", Context.MODE_PRIVATE)
        }

    companion object {
        const val DEFAULT_PREFS_NAME = "whisperflow_hf_token"
        private const val KEY_HF_TOKEN = "hf_token"
    }
}
