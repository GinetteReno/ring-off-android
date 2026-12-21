package io.github.ginettereno.ringoff.net

import java.io.IOException

/** What can go wrong talking to Ring Off. The message is written for the person using the app. */
sealed class RingApiException(message: String) : IOException(message) {
    class InvalidServerUrl : RingApiException("Enter the HTTP or HTTPS address of your Ring Off server.")

    class CleartextNotAllowed : RingApiException(
        "Use an https address. Plain http is allowed only for addresses on your local network."
    )

    class InvalidResponse : RingApiException(
        "This address didn’t return a Ring Off response. Check the server address."
    )

    class Unauthorized : RingApiException("Sign in to Ring Off to continue.")

    class Rejected(val status: Int, val detail: String?) :
        RingApiException(detail?.let(::sentence) ?: "The server returned an error (HTTP $status).")
}

/** Server text such as "Internal Server Error" reads as a sentence after the app's own. */
private fun sentence(text: String): String = text.trim().let { if (it.endsWith('.') || it.endsWith('!') || it.endsWith('?')) it else "$it." }

/** Why Talk cannot start for a camera. */
class IntercomUnavailableException(val reason: Reason) : Exception(reason.name) {
    enum class Reason {
        /** The camera has no usable Ring device id. */
        NoDeviceId,

        /** The server address is plain http to a non-local host. */
        NeedsHttps,

        /** There is no Ring Off session cookie for this server. */
        NotSignedIn,
    }
}
