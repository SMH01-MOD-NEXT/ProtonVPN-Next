/*
 * Copyright (C) 2026 SMH01
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package ru.protonmod.next

import android.content.Context
import io.sentry.android.core.SentryAndroid
import ru.protonmod.next.data.local.SettingsManager
import ru.protonmod.next.utils.PiiScrubber
import ru.protonmod.next.utils.ProtonLogger
import ru.protonmod.next.utils.SentryCrashReporter
import ru.protonmod.next.utils.SentryEventSanitizer
import ru.protonmod.next.utils.SentryNoiseFilter
import ru.protonmod.next.vpn.SentryBridge

/**
 * Common initializer for the application (Sentry-enabled).
 */
object FlavorInitializer {
    @JvmStatic
    fun initializeOnMainThread(context: Context) {
        verifySecurityEnvironment(context)
    }

    @JvmStatic
    fun initialize(context: Context) {
        // Read settings synchronously
        val settingsManager = SettingsManager(context)
        val isAnalyticsEnabled = settingsManager.isAnalyticsEnabledSync()
        val isPerformanceEnabled = settingsManager.isPerformanceEnabledSync()
        val isSessionReplayEnabled = settingsManager.isSessionReplayEnabledSync()
        val isAnrEnabled = settingsManager.isAnrEnabledSync()
        val isMetricsEnabled = settingsManager.isMetricsEnabledSync()
        val isLogsEnabled = settingsManager.isLogsEnabledSync()

        // Sentry initialization
        SentryAndroid.init(context) { options ->
            options.dsn = SentryBridge.getSentryDsn()
            options.isDebug = BuildConfig.DEBUG

            options.isEnableNdk = false
            options.isEnableScopeSync = false
            options.isSendDefaultPii = false

            options.setBeforeSend { event, _ ->
                val currentCrashEnabled = settingsManager.isCrashReportsEnabledSync()
                val currentNonFatalEnabled = settingsManager.isNonFatalEnabledSync()
                
                if (event.isCrashed && !currentCrashEnabled) return@setBeforeSend null
                // Error reporting is independent from optional usage analytics.
                // Standard builds send crashes and handled errors by default while
                // breadcrumbs, logs, metrics, tracing and replay remain opt-in.
                if (!event.isCrashed && !currentNonFatalEnabled) return@setBeforeSend null

                // Drop network, OS and upstream-server noise that is not actionable.
                if (SentryNoiseFilter.isNoise(event)) return@setBeforeSend null
                // Retrofit HTTP failures carry no in-app frames; the endpoint path tells which
                // API answered (ANDROID-1YY: 404 without any hint of the request).
                SentryNoiseFilter.httpFailureTags(event.throwable).forEach { (key, value) -> event.setTag(key, value) }

                event.message?.let {
                    it.message = PiiScrubber.scrub(it.message)
                    it.formatted = PiiScrubber.scrub(it.formatted)
                    it.params = it.params?.map(PiiScrubber::scrub)
                }
                event.exceptions?.forEach { ex -> ex.value = PiiScrubber.scrub(ex.value) }
                SentryEventSanitizer.scrub(event)
                event.exceptions?.forEach { exception ->
                    exception.stacktrace?.frames?.forEach { frame -> frame.vars = null }
                }
                event
            }

            options.setBeforeBreadcrumb { breadcrumb, _ ->
                if (!settingsManager.isAnalyticsEnabledSync()) null
                else breadcrumb.apply { SentryEventSanitizer.scrubBreadcrumb(this) }
            }
            options.setBeforeSendTransaction { transaction, _ ->
                if (!settingsManager.isPerformanceEnabledSync() || PiiScrubber.scrub(transaction.transaction) != transaction.transaction) null
                else transaction.apply {
                    SentryEventSanitizer.scrub(this)
                    // Span descriptions are immutable in this SDK; discard sensitive spans.
                    transaction.spans.removeAll { it.description != null && PiiScrubber.scrub(it.description) != it.description }
                    transaction.spans.forEach { span ->
                        @Suppress("UNCHECKED_CAST")
                        val data = PiiScrubber.scrubValue(span.data) as? Map<String, Any>
                        span.data = data
                    }
                }
            }
            options.logs.setBeforeSend { log ->
                if (!settingsManager.isLogsEnabledSync()) null
                else log.apply { body = PiiScrubber.scrub(body); attributes = null }
            }

            options.tracesSampleRate = if (isPerformanceEnabled) 1.0 else 0.0
            options.profilesSampleRate = if (isPerformanceEnabled) 1.0 else 0.0
            options.isEnableAutoSessionTracking = isAnalyticsEnabled
            options.isAnrEnabled = isAnrEnabled
            options.isEnableAppStartProfiling = false
            options.isEnableUserInteractionTracing = isAnalyticsEnabled
            options.metrics.isEnabled = isMetricsEnabled
            options.logs.isEnabled = isLogsEnabled
            options.isAttachScreenshot = false
            options.isAttachViewHierarchy = false

            if (isSessionReplayEnabled) {
                options.sessionReplay.sessionSampleRate = 1.0
                options.sessionReplay.onErrorSampleRate = 1.0
            } else {
                options.sessionReplay.sessionSampleRate = 0.0
                options.sessionReplay.onErrorSampleRate = 0.0
            }
        }

        // Set the Sentry reporter in ProtonLogger
        ProtonLogger.crashReporter = SentryCrashReporter()
    }

    @JvmStatic
    private fun verifySecurityEnvironment(context: Context) {
        // No-op honeypot
    }
}
