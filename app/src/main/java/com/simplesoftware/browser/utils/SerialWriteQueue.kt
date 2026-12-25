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
    private val pendingJobs = LinkedHashSet<Job>()
    private var flushSignal = CompletableDeferred<Unit>()

    /**
     * Should be called from the main thread: the order of writes is the order of calls.
     * When [delayMs] > 0, the write waits up to [delayMs] from enqueue time before running so
     * non-urgent persistence does not compete with foreground page loads; [flush], [awaitPending],
     * or any immediate write ([delayMs] == 0) wakes it immediately while preserving FIFO order.
     */
    @MainThread
    fun enqueue(delayMs: Long = 0L, write: suspend () -> Unit): Job {
        if (delayMs <= 0L) {
            flush()
        }
        val signal = flushSignal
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
            pendingJobs.add(job)
            job.invokeOnCompletion { scope.launch { pendingJobs.remove(job) } }
        }
        return job
    }

    /**
     * Cancels any active settle delay on already-enqueued deferred writes so they run immediately.
     */
    @MainThread
    fun flush() {
        flushSignal.complete(Unit)
        flushSignal = CompletableDeferred()
    }

    /**
     * Waits until all writes enqueued before and during this call are done,
     * flushing any deferred writes immediately.
     */
    @MainThread
    suspend fun awaitPending() {
        flush()
        while (pendingJobs.isNotEmpty()) {
            pendingJobs.toList().joinAll()
            pendingJobs.removeAll { it.isCompleted }
        }
    }
}
