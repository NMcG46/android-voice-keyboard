package com.kafkasl.phonewhisper

import okhttp3.OkHttpClient
import java.util.concurrent.Executors

/**
 * The one network client. Everything that talks to a server adapts it with newBuilder, so they share their
 * threads, open connections and the phone's list of trusted certificates, which is slow to load.
 */
object Net {
    val client: OkHttpClient by lazy { OkHttpClient() }

    private val background = Executors.newCachedThreadPool { Thread(it, "net-start").apply { isDaemon = true } }

    /** For work that would otherwise hold up the screen. */
    fun later(work: () -> Unit) = background.execute(work)

    /** Loads the slow parts ahead of the first dictation. Opens no connection. */
    fun prepare() = later { client.sslSocketFactory }
}
