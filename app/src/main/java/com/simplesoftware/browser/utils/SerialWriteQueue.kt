package com.simplesoftware.browser.utils

import androidx.annotation.MainThread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Runs write operations one by one, in the order they were enqueued, in a [scope]
 * that outlives activities and models (so the writes are not cancelled when they are destroyed).
 */
class SerialWriteQueue(private val scope: CoroutineScope) {
    private val mutex = Mutex()
    private val stateLock = Any()
    private val pendingJobs = LinkedHashSet<Job>()
    private var flushSignal = CompletableDeferred<Unit>()

    /**
     * Should normally be called from the main thread so write order matches call order,
     * though internal queue state is synchronized for rare off-main callers.
     * When [delayMs] > 0, the write waits up to [delayMs] from enqueue time before running so
     * non-urgent persistence does not compete with foreground page loads; [flush], [awaitPending],
     * or any immediate write ([delayMs] <= 0) wakes it immediately while preserving FIFO order.
     */
    fun enqueue(delayMs: Long = 0L, write: suspend () -> Unit): Job {
        val toComplete: CompletableDeferred<Unit>?
        val signal = synchronized(stateLock) {
            toComplete = if (delayMs <= 0L) swapFlushSignalLocked() else null
            flushSignal
        }
        val delayJob = if (delayMs > 0L) {
            scope.launch { withTimeoutOrNull(delayMs) { signal.await() } }
        } else {
            null
        }
        val job = scope.launch {
            mutex.withLock {
                delayJob?.join()
                write()
            }
        }
        if (!job.isCompleted) {
            synchronized(stateLock) {
                if (!job.isCompleted) pendingJobs.add(job)
            }
            job.invokeOnCompletion {
                synchronized(stateLock) { pendingJobs.remove(job) }
            }
        }
        toComplete?.complete(Unit)
        return job
    }

    /**
     * Cancels any active settle delay on already-enqueued deferred writes so they run immediately.
     */
    fun flush() {
        val toComplete = synchronized(stateLock) { swapFlushSignalLocked() }
        toComplete.complete(Unit)
    }

    private fun swapFlushSignalLocked(): CompletableDeferred<Unit> {
        val previous = flushSignal
        flushSignal = CompletableDeferred()
        return previous
    }

    /**
     * Waits until all writes enqueued before and during this call are done,
     * flushing any deferred writes on every iteration.
     */
    @MainThread
    suspend fun awaitPending() {
        while (true) {
            val (toComplete, snapshot) = synchronized(stateLock) {
                val previous = swapFlushSignalLocked()
                if (pendingJobs.isEmpty()) {
                    previous to null
                } else {
                    previous to pendingJobs.toList()
                }
            }
            toComplete.complete(Unit)
            if (snapshot == null) return
            snapshot.joinAll()
            synchronized(stateLock) {
                pendingJobs.removeAll { it.isCompleted }
            }
        }
    }
}
