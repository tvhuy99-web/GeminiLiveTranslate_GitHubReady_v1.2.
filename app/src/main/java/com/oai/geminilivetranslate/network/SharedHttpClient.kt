package com.oai.geminilivetranslate.network

import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Process-wide OkHttpClient sharing a single connection pool and dispatcher thread pool.
 *
 * Call [newBuilder] to derive clients with custom timeouts, ping intervals, or redirect rules.
 * Pass `isolatedCancellation = true` for clients that call `dispatcher.cancelAll()` on close so
 * cancellation stays scoped to that client while still sharing the app's thread & connection pools.
 * Do NOT call `dispatcher.executorService.shutdown()` or `connectionPool.evictAll()` on derived
 * clients because they share the underlying pools with the rest of the app.
 */
object SharedHttpClient {
    val base: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    fun newBuilder(isolatedCancellation: Boolean = false): OkHttpClient.Builder {
        val builder = base.newBuilder()
        if (isolatedCancellation) {
            builder.dispatcher(Dispatcher(base.dispatcher.executorService))
        }
        return builder
    }
}
