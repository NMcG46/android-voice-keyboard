package com.kafkasl.phonewhisper

import android.os.Build

/**
 * What phone this is, so that help uses the words the person really sees in its settings.
 * Only what changes the steps is told apart. Everything stays on the phone.
 */
data class Phone(val maker: String, val model: String, val sdk: Int, val release: String, val oneUi: String? = null) {
    val samsung get() = maker.equals("samsung", ignoreCase = true)
    private val xiaomi get() = maker.lowercase() in setOf("xiaomi", "redmi", "poco")

    /** Such as "Galaxy S23+" or "Pixel 9". */
    val name: String = when {
        samsung -> GALAXY[model.uppercase().take(7)] ?: "Samsung Galaxy"
        model.startsWith(maker, ignoreCase = true) || maker.equals("google", ignoreCase = true) -> model
        else -> "${maker.replaceFirstChar { it.uppercase() }} $model".trim()
    }

    /** Such as "Android 16, One UI 8.5". */
    val system: String = "Android $release" + (oneUi?.let { ", One UI $it" } ?: "")

    /** The row in accessibility settings that leads to services from apps. */
    val accessibilityGroup = if (samsung) "Installed apps" else "Downloaded apps"

    /** The title of the pop-up that blocks a new app's switch. */
    val blockedTitle = if (sdk >= 35) "App was denied access" else "Restricted setting"

    /** How to get to the list of keyboards by hand. */
    val keyboardPath = when {
        samsung -> "Settings, General management, Keyboard list and default"
        sdk >= 33 && maker.equals("google", ignoreCase = true) -> "Settings, System, Keyboard, On-screen keyboard"
        else -> "Settings, then search for \"keyboard\""
    }

    val batteryPath = when {
        samsung -> "Battery, then Unrestricted"
        xiaomi -> "Battery saver, then No restrictions. Turn on Autostart too"
        sdk >= 34 -> "App battery usage, Allow background usage, then Unrestricted"
        else -> "Battery, then Unrestricted"
    }

    companion object {
        /** The first seven characters of the model number. The rest is the region. */
        private val GALAXY = mapOf(
            "SM-S901" to "Galaxy S22", "SM-S906" to "Galaxy S22+", "SM-S908" to "Galaxy S22 Ultra",
            "SM-S911" to "Galaxy S23", "SM-S916" to "Galaxy S23+", "SM-S918" to "Galaxy S23 Ultra", "SM-S711" to "Galaxy S23 FE",
            "SM-S921" to "Galaxy S24", "SM-S926" to "Galaxy S24+", "SM-S928" to "Galaxy S24 Ultra", "SM-S721" to "Galaxy S24 FE",
            "SM-S931" to "Galaxy S25", "SM-S936" to "Galaxy S25+", "SM-S938" to "Galaxy S25 Ultra", "SM-S937" to "Galaxy S25 Edge",
            "SM-S942" to "Galaxy S26", "SM-S948" to "Galaxy S26 Ultra",
        )

        /** Replaced in tests. */
        var current: Phone = read()

        private fun read() = Phone(Build.MANUFACTURER.orEmpty(), Build.MODEL.orEmpty(), Build.VERSION.SDK_INT,
            Build.VERSION.RELEASE.orEmpty(), oneUiOf(samsungLevel()))

        /** Samsung counts One UI 8.5 as 170500. */
        internal fun oneUiOf(level: Int): String? {
            if (level < 100000) return null
            val major = level / 10000 - 9
            val minor = level / 100 % 100
            return if (minor == 0) "$major" else "$major.$minor"
        }

        private fun samsungLevel() = try {
            Build.VERSION::class.java.getField("SEM_PLATFORM_INT").getInt(null)
        } catch (_: Exception) { 0 }
    }
}
