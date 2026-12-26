/*
 * Copyright (C) 2026 LeanBitLab
 * SPDX-License-Identifier: GPL-3.0-only
 */
package helium314.keyboard.latin.utils

import androidx.annotation.VisibleForTesting
import helium314.keyboard.latin.common.Links
import android.content.Context
import android.content.SharedPreferences
import helium314.keyboard.latin.R
import helium314.keyboard.latin.RichInputMethodManager
import java.util.Locale

/**
 * Service for proofreading text using Google's Gemini AI API or HuggingFace Inference API.
 * Stores the API key securely using EncryptedSharedPreferences (API 23+)
 * or regular SharedPreferences with obfuscation (API 21-22).
 */
class ProofreadService(private val context: Context) {

    enum class AIProvider {
        GEMINI, GROQ, OPENAI
    }

    // Creating EncryptedSharedPreferences is slow (Keystore + keyset decryption) and settings screens create
    // many ProofreadService instances, so the encrypted prefs are created once per process and shared
    private val securePrefs: SharedPreferences by lazy { getSecurePrefs(context) }

    fun getPrefs(): SharedPreferences = context.prefs()

    // Provider selection
    fun getProvider(): AIProvider {
        val providerStr = context.prefs().getString(KEY_PROVIDER, AIProvider.GEMINI.name)
        return try {
            AIProvider.valueOf(providerStr ?: AIProvider.GEMINI.name)
        } catch (e: IllegalArgumentException) {
            AIProvider.GEMINI
        }
    }

    fun setProvider(provider: AIProvider) {
        context.prefs().edit().putString(KEY_PROVIDER, provider.name).apply()
    }

    // Gemini API key
    fun getApiKey(): String? = securePrefs.getString(KEY_API_KEY, null)?.takeIf { it.isNotBlank() }

    fun setApiKey(apiKey: String?) {
        securePrefs.edit().apply {
            if (apiKey.isNullOrBlank()) {
                remove(KEY_API_KEY)
            } else {
                putString(KEY_API_KEY, apiKey.trim())
            }
            apply()
        }
    }

    fun hasApiKey(): Boolean = !getApiKey().isNullOrBlank()

    fun getSecureSettings(): Map<String, Any?> = securePrefs.all

    fun restoreSecureSettings(map: Map<String, Any?>) {
        val editor = securePrefs.edit()
        map.forEach { (key, value) ->
            when (value) {
                is String -> editor.putString(key, value)
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is Set<*> -> {
                    @Suppress("UNCHECKED_CAST")
                    editor.putStringSet(key, value as Set<String>)
                }
            }
        }
        editor.apply()
    }

    fun clearSecureSettings() {
        securePrefs.edit().clear().apply()
    }

    suspend fun fetchAvailableModels(provider: AIProvider): List<String> = emptyList()

    suspend fun fetchAvailableVoiceModels(provider: AIProvider): List<String> = emptyList()

    // Offline compatibility methods
    fun getModelPath(): String? = null
    fun setModelPath(path: String?) { /* No-op for standard flavor */ }
    fun unloadModel() { /* No-op */ }
    fun getSystemPrompt(): String = "Fix grammar and spelling"
    fun setSystemPrompt(prompt: String) { /* No-op */ }
    fun getTranslateSystemPrompt(): String = ""
    fun setTranslateSystemPrompt(prompt: String) { /* No-op */ }
    fun getDecoderPath(): String? = null
    fun setDecoderPath(path: String?) { /* No-op */ }
    fun getTokenizerPath(): String? = null
    fun setTokenizerPath(path: String?) { /* No-op */ }

    // Gemini model
    fun getModelName(): String = securePrefs.getString(KEY_MODEL_NAME, DEFAULT_MODEL) ?: DEFAULT_MODEL

    fun setModelName(modelName: String) {
        securePrefs.edit().putString(KEY_MODEL_NAME, modelName).apply()
    }

    fun getTranslateModelName(): String = securePrefs.getString(KEY_TRANSLATE_MODEL_NAME, "") ?: ""

    fun setTranslateModelName(modelName: String) {
        securePrefs.edit().putString(KEY_TRANSLATE_MODEL_NAME, modelName).apply()
    }

    fun getVoiceGeminiModel(): String = securePrefs.getString(KEY_VOICE_GEMINI_MODEL, DEFAULT_VOICE_GEMINI_MODEL) ?: DEFAULT_VOICE_GEMINI_MODEL

    fun setVoiceGeminiModel(modelName: String) {
        securePrefs.edit().putString(KEY_VOICE_GEMINI_MODEL, modelName.trim()).apply()
    }

    // Source language
    fun getSourceLanguage(): String {
        val lang = securePrefs.getString(KEY_SOURCE_LANGUAGE, DEFAULT_SOURCE_LANGUAGE) ?: DEFAULT_SOURCE_LANGUAGE
        return if (lang.equals("Auto", ignoreCase = true) || lang.equals("Auto Detect", ignoreCase = true)) "auto" else lang
    }

    fun setSourceLanguage(language: String) {
        securePrefs.edit().putString(KEY_SOURCE_LANGUAGE, language).apply()
    }

    // Target language
    fun getTargetLanguage(): String {
        val lang = securePrefs.getString(KEY_TARGET_LANGUAGE, DEFAULT_TARGET_LANGUAGE) ?: DEFAULT_TARGET_LANGUAGE
        return if (lang.equals("English", ignoreCase = true)) "en" else lang
    }

    fun setTargetLanguage(language: String) {
        securePrefs.edit().putString(KEY_TARGET_LANGUAGE, language).apply()
    }

    fun getResolvedTargetLanguage(): String {
        val lang = getTargetLanguage()
        if (lang.equals("keyboard", ignoreCase = true) || lang.equals("default", ignoreCase = true)) {
            try {
                val currentSubtype = RichInputMethodManager.getInstance().currentSubtype
                val keyboardLang = currentSubtype.locale.language
                if (keyboardLang.isNotBlank() && keyboardLang != "zz") {
                    return keyboardLang.lowercase()
                }
            } catch (_: Throwable) {}
            return "en"
        }
        return lang
    }

    // HuggingFace token (optional)
    fun getHuggingFaceToken(): String? = securePrefs.getString(KEY_HF_TOKEN, null)?.takeIf { it.isNotBlank() }

    fun setHuggingFaceToken(token: String?) {
        securePrefs.edit().apply {
            if (token.isNullOrBlank()) {
                remove(KEY_HF_TOKEN)
            } else {
                putString(KEY_HF_TOKEN, token.trim())
            }
            apply()
        }
    }

    // HuggingFace model name
    fun getHuggingFaceModel(): String = securePrefs.getString(KEY_HF_MODEL, DEFAULT_HF_MODEL) ?: DEFAULT_HF_MODEL

    fun setHuggingFaceModel(model: String) {
        securePrefs.edit().putString(KEY_HF_MODEL, model.trim()).apply()
    }

    fun getTranslateHuggingFaceModel(): String = securePrefs.getString(KEY_TRANSLATE_HF_MODEL, "") ?: ""

    fun setTranslateHuggingFaceModel(model: String) {
        securePrefs.edit().putString(KEY_TRANSLATE_HF_MODEL, model.trim()).apply()
    }

    fun getVoiceHuggingFaceModel(): String = securePrefs.getString(KEY_VOICE_HF_MODEL, DEFAULT_VOICE_HF_MODEL) ?: DEFAULT_VOICE_HF_MODEL

    fun setVoiceHuggingFaceModel(model: String) {
        securePrefs.edit().putString(KEY_VOICE_HF_MODEL, model.trim()).apply()
    }


    // HuggingFace API endpoint
    fun getHuggingFaceEndpoint(): String {
        val provider = getProvider()
        // If provider is GROQ, always use GROQ_ENDPOINT. 
        // We don't want a saved OpenAI endpoint to override it.
        if (provider == AIProvider.GROQ) return context.getString(R.string.config_groq_chat_endpoint)
        
        val defaultEndpoint = context.getString(R.string.config_default_hf_endpoint)
        return securePrefs.getString(KEY_HF_ENDPOINT, defaultEndpoint) ?: defaultEndpoint
    }

    fun setHuggingFaceEndpoint(endpoint: String) {
        securePrefs.edit().putString(KEY_HF_ENDPOINT, endpoint.trim()).apply()
    }

    fun isAllowInsecureConnections(): Boolean =
        context.prefs().getBoolean(
            helium314.keyboard.latin.settings.Settings.PREF_AI_ALLOW_INSECURE_CONNECTIONS,
            helium314.keyboard.latin.settings.Defaults.PREF_AI_ALLOW_INSECURE_CONNECTIONS
        )

    fun getCloudMaxTokens(): Int =
        context.prefs().getInt(
            helium314.keyboard.latin.settings.Settings.PREF_CLOUD_AI_MAX_TOKENS,
            helium314.keyboard.latin.settings.Defaults.PREF_CLOUD_AI_MAX_TOKENS
        )

    /** thinking counts too for Gemini, so it keeps its higher limit until the user sets one */
    @VisibleForTesting
    internal fun getGeminiMaxTokens(): Int =
        if (context.prefs().contains(helium314.keyboard.latin.settings.Settings.PREF_CLOUD_AI_MAX_TOKENS)) getCloudMaxTokens()
        else 8192

    fun isOpenAiUseMaxCompletionTokens(): Boolean =
        context.prefs().getBoolean(
            helium314.keyboard.latin.settings.Settings.PREF_OPENAI_USE_MAX_COMPLETION_TOKENS,
            helium314.keyboard.latin.settings.Defaults.PREF_OPENAI_USE_MAX_COMPLETION_TOKENS
        )

    fun setOpenAiUseMaxCompletionTokens(use: Boolean) {
        context.prefs().edit().putBoolean(
            helium314.keyboard.latin.settings.Settings.PREF_OPENAI_USE_MAX_COMPLETION_TOKENS,
            use
        ).apply()
    }

    fun isOpenAiOmitTemperature(): Boolean =
        context.prefs().getBoolean(
            helium314.keyboard.latin.settings.Settings.PREF_OPENAI_OMIT_TEMPERATURE,
            helium314.keyboard.latin.settings.Defaults.PREF_OPENAI_OMIT_TEMPERATURE
        )

    fun setOpenAiOmitTemperature(omit: Boolean) {
        context.prefs().edit().putBoolean(
            helium314.keyboard.latin.settings.Settings.PREF_OPENAI_OMIT_TEMPERATURE,
            omit
        ).apply()
    }


    private fun unavailable(): Result<String> = Result.failure(ProofreadException("Not available in this keyboard"))

    suspend fun testApiKey(): Result<String> = unavailable()

    suspend fun proofread(text: String, overridePrompt: String? = null, showThinking: Boolean = false): Result<String> = unavailable()

    suspend fun translate(text: String): Result<String> = unavailable()

    // Groq token
    fun getGroqToken(): String? = securePrefs.getString(KEY_GROQ_TOKEN, null)?.takeIf { it.isNotBlank() }

    fun setGroqToken(token: String?) {
        securePrefs.edit().apply {
            if (token.isNullOrBlank()) {
                remove(KEY_GROQ_TOKEN)
            } else {
                putString(KEY_GROQ_TOKEN, token.trim())
            }
            apply()
        }
    }

    // Groq model name
    fun getGroqModel(): String = securePrefs.getString(KEY_GROQ_MODEL, GroqModels.DEFAULT_MODEL) ?: GroqModels.DEFAULT_MODEL

    fun setGroqModel(model: String) {
        securePrefs.edit().putString(KEY_GROQ_MODEL, model.trim()).apply()
    }

    fun getTranslateGroqModel(): String = securePrefs.getString(KEY_TRANSLATE_GROQ_MODEL, "") ?: ""

    fun setTranslateGroqModel(model: String) {
        securePrefs.edit().putString(KEY_TRANSLATE_GROQ_MODEL, model.trim()).apply()
    }

    fun getVoiceGroqModel(): String = securePrefs.getString(KEY_VOICE_GROQ_MODEL, GroqModels.DEFAULT_VOICE_MODEL) ?: GroqModels.DEFAULT_VOICE_MODEL

    fun setVoiceGroqModel(model: String) {
        securePrefs.edit().putString(KEY_VOICE_GROQ_MODEL, model.trim()).apply()
    }

    // ======================== HuggingFace/Groq Implementation ========================

    class ProofreadException(message: String) : Exception(message)
    class TranslateException(message: String) : Exception(message)

    companion object {
        private fun getSecurePrefs(context: Context): SharedPreferences =
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        private const val PREFS_NAME = "gemini_prefs"
        private const val KEY_API_KEY = "gemini_api_key"
        private const val KEY_MODEL_NAME = "gemini_model_name"
        private const val KEY_TRANSLATE_MODEL_NAME = "translate_gemini_model_name"
        private const val KEY_TARGET_LANGUAGE = "gemini_target_language"
        private const val KEY_SOURCE_LANGUAGE = "pref_translation_source_language"
        private const val KEY_PROVIDER = "ai_provider"
        private const val KEY_HF_TOKEN = "huggingface_token"
        private const val KEY_HF_MODEL = "huggingface_model"
        private const val KEY_TRANSLATE_HF_MODEL = "translate_huggingface_model"
        private const val KEY_HF_ENDPOINT = "huggingface_endpoint"
        private const val KEY_GROQ_TOKEN = "groq_token"
        private const val KEY_GROQ_MODEL = "groq_model"
        private const val KEY_TRANSLATE_GROQ_MODEL = "translate_groq_model"
        private const val KEY_VOICE_GROQ_MODEL = "voice_groq_model"
        private const val KEY_VOICE_GEMINI_MODEL = "voice_gemini_model"
        private const val KEY_VOICE_HF_MODEL = "voice_huggingface_model"
        private const val DEFAULT_TARGET_LANGUAGE = "keyboard"
        private const val DEFAULT_SOURCE_LANGUAGE = "auto"
        private const val DEFAULT_HF_MODEL = "gpt-4o-mini"
        const val DEFAULT_VOICE_GEMINI_MODEL = "gemini-flash-latest"
        const val DEFAULT_VOICE_HF_MODEL = "whisper-1"
        
        val AVAILABLE_MODELS = listOf(
            "gemini-2.5-flash",
            "gemini-2.5-pro",
            "gemini-flash-latest",
            "gemini-flash-lite-latest",
            "gemini-pro-latest",
            "gemini-3.1-pro-preview",
            "gemini-3.1-pro-preview-customtools",
            "gemini-3-pro-preview",
            "gemini-3-flash-preview",
            "deep-research-pro-preview-12-2025",
            "gemma-3-27b-it",
            "gemma-3-12b-it",
            "gemma-3-4b-it",
            "gemma-3-1b-it",
            "gemma-3n-e4b-it",
            "gemma-3n-e2b-it"
        )
        private const val DEFAULT_MODEL = "gemini-flash-latest"
    }
}
