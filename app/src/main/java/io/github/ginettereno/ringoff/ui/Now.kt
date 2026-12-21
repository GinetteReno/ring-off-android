package io.github.ginettereno.ringoff.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import java.time.Instant
import kotlinx.coroutines.delay

/** The current time, updated every [periodMillis] while on screen, for "5 mins ago" labels. */
@Composable
fun rememberNow(periodMillis: Long = 30_000): State<Instant> = produceState(Instant.now(), periodMillis) {
    while (true) {
        delay(periodMillis)
        value = Instant.now()
    }
}
