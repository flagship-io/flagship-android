package com.abtasty.flagship.wingify

import com.abtasty.flagship.main.Flagship
import com.abtasty.flagship.utils.FlagshipLogManager
import com.abtasty.flagship.utils.LogManager
import com.wingify.Wingify
import com.wingify.interfaces.IWingifyInitCallback
import com.wingify.models.user.WingifyInitOptions
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Coordinates optional Wingify FME initialization alongside ABTasty Flagship.
 */
object WingifyInitCoordinator {

    private val ready = AtomicBoolean(false)
    private val configured = AtomicBoolean(false)
    /** Bumped by [reset] so an in-flight init callback from a previous cycle is ignored. */
    private val generation = AtomicInteger(0)
    private val clientRef = AtomicReference<Wingify?>(null)
    private val pendingWaiters = CopyOnWriteArrayList<CompletableDeferred<Boolean>>()

    val isConfigured: Boolean
        get() = configured.get()

    val isReady: Boolean
        get() = ready.get()

    fun client(): Wingify? = clientRef.get()

    fun initialize(options: WingifyInitOptions) {
        configured.set(true)
        if (ready.get() && clientRef.get() != null) {
            return
        }
        ensureLoggerConfigured(options)
        val initGeneration = generation.get()
        Wingify.init(options, object : IWingifyInitCallback {
            override fun wingifyInitSuccess(wingifyClient: Wingify, message: String) {
                // Ignore a callback that belongs to a previous start/stop cycle.
                if (generation.get() != initGeneration) return
                clientRef.set(wingifyClient)
                ready.set(true)
                WingifyEventKeys.refreshFromClient(wingifyClient)
                FlagshipLogManager.log(
                    FlagshipLogManager.Tag.INITIALIZATION,
                    LogManager.Level.INFO,
                    "Wingify engine initialized"
                )
                completePending(true)
            }

            override fun wingifyInitFailed(message: String) {
                if (generation.get() != initGeneration) return
                FlagshipLogManager.log(
                    FlagshipLogManager.Tag.INITIALIZATION,
                    LogManager.Level.ERROR,
                    "Wingify engine failed to initialize: $message"
                )
                completePending(false)
            }
        })
    }

    /**
     * Suspends until Wingify is ready or [timeoutMs] elapses.
     * @return true when the Wingify client is ready
     */
    suspend fun waitUntilReady(timeoutMs: Long = 15_000L): Boolean {
        if (ready.get()) return true
        if (!configured.get()) return false

        val waiter = CompletableDeferred<Boolean>()
        pendingWaiters.add(waiter)
        if (ready.get()) {
            pendingWaiters.remove(waiter)
            return true
        }

        val result = withTimeoutOrNull(timeoutMs) { waiter.await() } ?: false
        pendingWaiters.remove(waiter)
        return result || ready.get()
    }

    fun reset() {
        try {
            Wingify.clearAllInstances()
        } catch (_: Exception) {
            // ignore teardown errors
        }
        // Invalidate any in-flight Wingify.init callback: without this a callback that completes
        // after reset() would flip `ready` back on for a client that no longer exists.
        generation.incrementAndGet()
        ready.set(false)
        configured.set(false)
        clientRef.set(null)
        WingifyEventKeys.clear()
        completePending(false)
        pendingWaiters.clear()
    }

    private fun completePending(success: Boolean) {
        val waiters = pendingWaiters.toList()
        pendingWaiters.clear()
        waiters.forEach { deferred ->
            if (!deferred.isCompleted) deferred.complete(success)
        }
    }

    /**
     * Always align Wingify's logger `level` with Flagship's [LogManager.Level].
     * Other caller-configured logger keys (`prefix`, `transports`, …) are preserved;
     * no default `prefix` is added.
     */
    internal fun ensureLoggerConfigured(options: WingifyInitOptions) {
        val flagshipLevel = try {
            Flagship.getConfig().logLevel
        } catch (_: Exception) {
            LogManager.Level.ERROR
        }
        val configured = HashMap(options.logger)
        configured["level"] = mapFlagshipLevelToWingify(flagshipLevel)
        options.logger = configured
    }

    internal fun mapFlagshipLevelToWingify(level: LogManager.Level): String {
        return when (level) {
            LogManager.Level.NONE,
            LogManager.Level.EXCEPTIONS,
            LogManager.Level.ERROR -> "ERROR"
            LogManager.Level.WARNING -> "WARN"
            LogManager.Level.DEBUG -> "DEBUG"
            LogManager.Level.INFO -> "INFO"
            LogManager.Level.ALL -> "TRACE"
        }
    }
}
