package io.github.ginettereno.ringoff.ui

import io.github.ginettereno.ringoff.model.CameraStatus
import java.time.Duration
import java.time.Instant
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class FormatsTest {
    private val now = Instant.parse("2026-12-21T12:00:00Z")
    private fun ago(duration: Duration, wide: Boolean = false) = Formats.age(now.minus(duration), now, wide)

    @Test
    fun ages() {
        assertEquals("just now", ago(Duration.ofSeconds(0)))
        assertEquals("just now", ago(Duration.ofSeconds(59)))
        assertEquals("just now", ago(Duration.ofMinutes(-5)))
        assertEquals("1 min ago", ago(Duration.ofSeconds(60)))
        assertEquals("5 mins ago", ago(Duration.ofMinutes(5).plusSeconds(59)))
        assertEquals("59 mins ago", ago(Duration.ofMinutes(59)))
        assertEquals("1 hr ago", ago(Duration.ofMinutes(60)))
        assertEquals("23 hrs ago", ago(Duration.ofHours(23)))
        assertEquals("1 day ago", ago(Duration.ofHours(24)))
        assertEquals("6 days ago", ago(Duration.ofDays(6)))
        assertEquals("1 wk ago", ago(Duration.ofDays(7)))
        assertEquals("4 wks ago", ago(Duration.ofDays(29)))
        assertEquals("1 mo ago", ago(Duration.ofDays(30)))
        assertEquals("12 mos ago", ago(Duration.ofDays(364)))
        assertEquals("1 yr ago", ago(Duration.ofDays(365)))
        assertEquals("3 yrs ago", ago(Duration.ofDays(3 * 365 + 1)))
    }

    @Test
    fun spokenAges() {
        assertEquals("1 minute ago", ago(Duration.ofMinutes(1), wide = true))
        assertEquals("5 minutes ago", ago(Duration.ofMinutes(5), wide = true))
        assertEquals("2 hours ago", ago(Duration.ofHours(2), wide = true))
        assertEquals("2 weeks ago", ago(Duration.ofDays(14), wide = true))
    }

    @Test
    fun sizesLikeTheIphone() {
        val us = Locale.US
        assertEquals("0 bytes", Formats.bytes(0, us))
        assertEquals("1 byte", Formats.bytes(1, us))
        assertEquals("999 bytes", Formats.bytes(999, us))
        assertEquals("1 KB", Formats.bytes(1_000, us))
        assertEquals("812 KB", Formats.bytes(812_345, us))
        assertEquals("1 MB", Formats.bytes(999_999, us))
        assertEquals("94 KB", Formats.bytes(94_395, us))
        assertEquals("33.7 MB", Formats.bytes(33_671_071, us))
        assertEquals("30 MB", Formats.bytes(30_000_000, us))
        assertEquals("167.1 MB", Formats.bytes(167_138_000, us))
        assertEquals("1.2 GB", Formats.bytes(1_200_000_000, us))
        assertEquals("1.41 GB", Formats.bytes(1_410_234_000, us))
        assertEquals("2.5 TB", Formats.bytes(2_500_000_000_000, us))
        assertEquals("33,7 MB", Formats.bytes(33_671_071, Locale.GERMANY))
    }

    @Test
    fun counts() {
        assertEquals("1 clip", Formats.count(1, "clip"))
        assertEquals("0 clips", Formats.count(0, "clip"))
        assertEquals("44 clips", Formats.count(44, "clip"))
        assertEquals("30 days", Formats.count(30, "day"))
    }

    @Test
    fun spokenReadings() {
        val status = CameraStatus(61, -60, now.minus(Duration.ofMinutes(5)))
        assertEquals(
            "Battery 61 percent, Wi-Fi signal minus 60 decibels relative to one milliwatt, updated 5 minutes ago",
            spokenReadings(status, now),
        )
        assertEquals("Battery 12 percent", spokenReadings(CameraStatus(12, null, null), now))
        assertEquals("", spokenReadings(CameraStatus(null, null, now), now))
        assertEquals("", spokenReadings(null, now))
    }
}
