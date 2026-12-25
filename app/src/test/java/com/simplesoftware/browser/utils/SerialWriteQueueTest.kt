package com.simplesoftware.browser.utils

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class SerialWriteQueueTest {
    @Test
    fun writesRunOneByOneInEnqueueOrder() = runTest {
        val queue = SerialWriteQueue(backgroundScope)
        val log = mutableListOf<String>()
        queue.enqueue { log += "a start"; delay(100); log += "a end" }
        queue.enqueue { log += "b start"; delay(10); log += "b end" }
        queue.enqueue { log += "c" }
        queue.awaitPending()
        assertEquals(listOf("a start", "a end", "b start", "b end", "c"), log)
    }

    @Test
    fun awaitPendingWaitsForAllWrites() = runTest {
        val queue = SerialWriteQueue(backgroundScope)
        var done = 0
        repeat(3) { queue.enqueue { delay(100); done++ } }
        queue.awaitPending()
        assertEquals(3, done)
    }

    @Test
    fun awaitPendingWaitsForWritesEnqueuedWhileWaiting() = runTest {
        val queue = SerialWriteQueue(backgroundScope)
        var secondDone = false
        queue.enqueue {
            delay(100)
            queue.enqueue { delay(100); secondDone = true }
        }
        queue.awaitPending()
        assertTrue(secondDone)
    }

    @Test
    fun awaitPendingReturnsImmediatelyWithoutWrites() = runTest {
        SerialWriteQueue(backgroundScope).awaitPending()
    }

    @Test
    fun writesAreNotCancelledWithTheCallerScope() = runTest {
        val queue = SerialWriteQueue(backgroundScope)
        val callerScope = CoroutineScope(coroutineContext + Job())
        var done = false
        callerScope.launch { queue.enqueue { delay(100); done = true } }
        runCurrent()
        callerScope.cancel()
        queue.awaitPending()
        assertTrue(done)
    }

    @Test
    fun returnedJobCompletesWithTheWrite() = runTest {
        val queue = SerialWriteQueue(backgroundScope)
        val job = queue.enqueue { delay(100) }
        assertFalse(job.isCompleted)
        job.join()
        assertTrue(job.isCompleted)
    }

    @Test
    fun deferredWriteWaitsUntilDelayElapses() = runTest {
        val queue = SerialWriteQueue(backgroundScope)
        var ran = false
        val job = queue.enqueue(delayMs = 1_500L) { ran = true }
        advanceTimeBy(1_499L)
        runCurrent()
        assertFalse(ran)
        assertFalse(job.isCompleted)

        advanceTimeBy(1L)
        runCurrent()
        assertTrue(ran)
        assertTrue(job.isCompleted)
    }

    @Test
    fun awaitPendingFlushesDeferredWritesImmediately() = runTest {
        val queue = SerialWriteQueue(backgroundScope)
        val log = mutableListOf<String>()
        queue.enqueue(delayMs = 5_000L) { log += "first" }
        queue.enqueue(delayMs = 5_000L) { log += "second" }
        runCurrent()
        assertTrue(log.isEmpty())

        queue.awaitPending()
        assertEquals(listOf("first", "second"), log)
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun awaitPendingFlushesDeferredWritesEnqueuedWhileWaiting() = runTest {
        val queue = SerialWriteQueue(backgroundScope)
        var nestedDone = false
        queue.enqueue {
            delay(50)
            queue.enqueue(delayMs = 5_000L) { nestedDone = true }
        }

        queue.awaitPending()
        assertTrue(nestedDone)
        assertEquals(50L, testScheduler.currentTime)
    }

    @Test
    fun immediateWriteFlushesDeferredWritesInFifoOrder() = runTest {
        val queue = SerialWriteQueue(backgroundScope)
        val log = mutableListOf<String>()
        queue.enqueue(delayMs = 5_000L) { log += "deferred" }
        runCurrent()
        assertTrue(log.isEmpty())

        queue.enqueue { log += "immediate" }
        queue.awaitPending()
        assertEquals(listOf("deferred", "immediate"), log)
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun backToBackDeferredWritesShareEnqueueDeadline() = runTest {
        val queue = SerialWriteQueue(backgroundScope)
        val log = mutableListOf<String>()
        queue.enqueue(delayMs = 1_500L) { log += "a" }
        queue.enqueue(delayMs = 1_500L) { log += "b" }

        advanceTimeBy(1_500L)
        runCurrent()
        assertEquals(listOf("a", "b"), log)
    }

    @Test
    fun concurrentEnqueueAndFlushDoNotThrowOrDropWrites() = runBlocking {
        val workerScope = CoroutineScope(Dispatchers.Default + Job())
        try {
            val queue = SerialWriteQueue(workerScope)
            val completed = AtomicInteger(0)
            val jobs = (0 until 8).map { worker ->
                launch(Dispatchers.Default) {
                    repeat(25) { i ->
                        queue.enqueue(delayMs = if (i % 2 == 0) 200L else 0L) {
                            completed.incrementAndGet()
                        }
                        if (i % 5 == 0 && worker % 2 == 0) {
                            queue.flush()
                        }
                    }
                }
            }
            jobs.forEach { it.join() }
            queue.awaitPending()
            assertEquals(200, completed.get())
        } finally {
            workerScope.cancel()
        }
    }

    @Test
    fun cancelledWriteIsCleanedUpAndAwaitPendingCompletes() = runTest {
        val queue = SerialWriteQueue(backgroundScope)
        val cancelled = queue.enqueue { delay(100) }
        cancelled.cancel()
        var ran = false
        queue.enqueue { ran = true }
        queue.awaitPending()
        assertTrue(cancelled.isCancelled)
        assertTrue(ran)
    }

    @Test
    fun failedWriteDoesNotStallQueueOrAwaitPending() = runTest {
        var caught: Throwable? = null
        val handler = kotlinx.coroutines.CoroutineExceptionHandler { _, t -> caught = t }
        val queueScope = CoroutineScope(backgroundScope.coroutineContext + kotlinx.coroutines.SupervisorJob() + handler)
        try {
            val queue = SerialWriteQueue(queueScope)
            val failed = queue.enqueue { error("boom") }
            var ranAfterFailure = false
            queue.enqueue { ranAfterFailure = true }
            queue.awaitPending()
            assertTrue(failed.isCancelled)
            assertEquals("boom", caught?.message)
            assertTrue(ranAfterFailure)
        } finally {
            queueScope.cancel()
        }
    }

    @Test
    // Unconfined dispatcher: the flushed write and its nested deferred enqueue run synchronously
    // inside flushSignal.complete(Unit), so this fails if the old signal is completed before the swap.
    fun deferredEnqueueInsideFlushedWriteKeepsItsDelay() = runTest(UnconfinedTestDispatcher()) {
        val queue = SerialWriteQueue(backgroundScope)
        var firstRan = false
        var secondRan = false
        queue.enqueue(delayMs = 5_000L) {
            firstRan = true
            queue.enqueue(delayMs = 1_500L) { secondRan = true }
        }
        runCurrent()
        assertFalse(firstRan)

        queue.flush()
        runCurrent()
        assertTrue(firstRan)
        assertFalse(secondRan)

        advanceTimeBy(1_499L)
        runCurrent()
        assertFalse(secondRan)

        advanceTimeBy(1L)
        runCurrent()
        assertTrue(secondRan)
    }
}
