package io.github.leerumax.hassclock.util

import android.os.Build
import io.github.leerumax.hassclock.BuildConfig

/**
 * User-Agent for requests to third-party services (RadioBrowser, station logos, Wikimedia…).
 *
 * Wikimedia rate-limits (HTTP 429) clients that do not identify themselves with a distinctive name
 * AND a contact URL or e-mail (Wikimedia Foundation User-Agent Policy); RadioBrowser asks for a
 * descriptive User-Agent too. Format: "Name/version (+contact URL) platform".
 */
object AppUserAgent {
    const val PROJECT_URL = "https://github.com/lamauny/hass-clock"

    val value: String by lazy {
        "HassClock/${BuildConfig.VERSION_NAME} (+$PROJECT_URL) Android/${Build.VERSION.RELEASE}"
    }
}
