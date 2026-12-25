package com.simplesoftware.browser.utils.activemodel

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

class ActiveModelTest {
    private class TestModel : ActiveModel() {
        var cleared = false
        override fun onClear() {
            cleared = true
        }
    }

    @Test
    fun modelScopeIsInitializedOnceAcrossConcurrentCallers() {
        val model = TestModel()
        val threads = 8
        val gate = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(threads)
        try {
            val futures = (1..threads).map {
                pool.submit(Callable<CoroutineScope> {
                    gate.await()
                    model.modelScope
                })
            }
            gate.countDown()
            val scopes = futures.map { it.get() }
            val first = scopes.first()
            assertTrue(first.isActive)
            for (scope in scopes) {
                assertSame(first, scope)
            }
            model.clear()
            assertTrue(model.cleared)
            assertFalse(first.isActive)
        } finally {
            pool.shutdownNow()
        }
    }
}
