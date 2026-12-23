package com.nova.downloader.engine

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.delay

/** Bütün bağlantıların ortak hız sınırı. Sınır indirme sürerken değiştirilebilir. */
@Singleton
class SpeedLimiter @Inject constructor() {
    @Volatile var bytesPerSecond: Long = 0
    private val lock = Any()
    private var nextFree = 0L

    suspend fun acquire(bytes: Int) {
        val rate = bytesPerSecond
        if (rate <= 0) return
        val wait = synchronized(lock) {
            val now = System.nanoTime()
            nextFree = maxOf(nextFree, now) + bytes * 1_000_000_000L / rate
            nextFree - now
        }
        if (wait > 1_000_000) delay(wait / 1_000_000)
    }
}
