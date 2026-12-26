package com.simplesoftware.browser.utils.activemodel

import android.app.Activity
import android.app.Application
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows

@RunWith(RobolectricTestRunner::class)
class ActiveModelsRepositoryTest {
    class SampleModel : ActiveModel() {
        var cleared = false
        override fun onClear() {
            cleared = true
        }
    }

    private lateinit var callbacks: Application.ActivityLifecycleCallbacks

    @Before
    fun setUp() {
        ActiveModelsRepository.releaseAll()
        val field = ActiveModelsRepository::class.java.getDeclaredField("activityLifecycleCallbacks")
            .apply { isAccessible = true }
        callbacks = field.get(ActiveModelsRepository) as Application.ActivityLifecycleCallbacks
    }

    @After
    fun tearDown() {
        ActiveModelsRepository.releaseAll()
    }

    @Test
    fun finishingActivityClearsUnusedModel() {
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        val activity = controller.get()
        val model = ActiveModelsRepository.get(SampleModel::class, activity)

        activity.finish()
        callbacks.onActivityDestroyed(activity)

        assertTrue(model.cleared)
        val next = ActiveModelsRepository.get(SampleModel::class, "other")
        assertNotSame(model, next)
    }

    @Test
    fun configChangeDetachesDestroyedActivityWithoutClearingModel() {
        val firstController = Robolectric.buildActivity(Activity::class.java).create()
        val first = firstController.get()
        val model = ActiveModelsRepository.get(SampleModel::class, first)

        // Simulate configuration change destruction (isChangingConfigurations = true)
        val changingActivity = object : Activity() {
            override fun isChangingConfigurations(): Boolean = true
        }
        val model2 = ActiveModelsRepository.get(SampleModel::class, changingActivity)
        assertSame(model, model2)

        callbacks.onActivityDestroyed(changingActivity)
        assertFalse(model.cleared)
        // Verify changingActivity was detached so it cannot leak, while model survives for first
        val holdersField = ActiveModelsRepository::class.java.getDeclaredField("holdersMap")
            .apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val holders = holdersField.get(ActiveModelsRepository) as Map<String, Any>
        val holder = holders[SampleModel::class.qualifiedName]!!
        val usersField = holder.javaClass.getDeclaredField("users").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val users = usersField.get(holder) as List<Any>
        assertFalse("Destroyed activity must not remain in holder.users", users.contains(changingActivity))
        assertTrue(users.contains(first))

        // Finishing the remaining activity clears the model
        first.finish()
        callbacks.onActivityDestroyed(first)
        assertTrue(model.cleared)
    }

    @Test
    fun nonConfigDestructionWithoutFinishStillReleasesModel() {
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        val activity = controller.get()
        val model = ActiveModelsRepository.get(SampleModel::class, activity)
        assertFalse(activity.isFinishing)
        assertFalse(activity.isChangingConfigurations)

        callbacks.onActivityDestroyed(activity)

        assertTrue(model.cleared)
    }
}
