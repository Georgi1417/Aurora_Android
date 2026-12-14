package com.aurora.cinema

/**
 * Central configuration constants for the Aurora native Android wrapper.
 * Values are sourced from BuildConfig so they stay aligned with app/build.gradle.kts.
 */
object AuroraConfig {
    const val BASE_URL: String = BuildConfig.AURORA_URL
    const val ORIGIN: String = BuildConfig.AURORA_ORIGIN
    const val HOST: String = BuildConfig.AURORA_HOST

    // Session keys managed by the Aurora web app
    const val KEY_AUTH_TOKEN: String = "aurora_auth_token"
    const val KEY_ACTIVE_PROFILE: String = "aurora_active_profile"

    // SharedPreferences storage
    const val PREFS_NAME: String = "aurora_auth_prefs"

    // UX timing thresholds (milliseconds)
    const val SPLASH_WAKEUP_DELAY_MS: Long = 4_000L
    const val SPLASH_EXTENDED_DELAY_MS: Long = 18_000L
    const val DOUBLE_BACK_EXIT_WINDOW_MS: Long = 2_000L
}
