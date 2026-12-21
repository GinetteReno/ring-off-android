package io.github.ginettereno.ringoff.net

import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** A failed request, said the way the person reads it in the app. */
fun Throwable.userMessage(): String = when (this) {
    is RingApiException -> message.orEmpty()
    is UnknownHostException -> "A server with this address couldn’t be found."
    is SocketTimeoutException -> "The server didn’t respond in time."
    is ConnectException, is NoRouteToHostException -> "Couldn’t connect to the server."
    is SSLException -> "A secure connection to the server couldn’t be made."
    is IOException -> "The connection to the server failed."
    else -> "Something went wrong."
}
