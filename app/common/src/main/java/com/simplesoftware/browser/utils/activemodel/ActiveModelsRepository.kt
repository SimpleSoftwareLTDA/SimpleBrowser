package com.simplesoftware.browser.utils.activemodel

import android.app.Activity
import android.app.Application
import android.os.Bundle
import androidx.annotation.MainThread
import kotlin.reflect.KClass

object ActiveModelsRepository {
  private val holdersMap = HashMap<String, StateModelHolder>()

  private class StateModelHolder(val activeModel: ActiveModel) {
    val users = ArrayList<Any>()
  }

  private val activityLifecycleCallbacks = object: Application.ActivityLifecycleCallbacks {
    override fun onActivityCreated(p0: Activity, p1: Bundle?) {
    }

    override fun onActivityStarted(p0: Activity) {
    }

    override fun onActivityResumed(p0: Activity) {
    }

    override fun onActivityPaused(p0: Activity) {
    }

    override fun onActivityStopped(p0: Activity) {
    }

    override fun onActivitySaveInstanceState(p0: Activity, p1: Bundle) {
    }

    override fun onActivityDestroyed(activity: Activity) {
      if (activity.isChangingConfigurations) {
        // Detach the dying activity reference so it cannot leak, while keeping models alive for the recreated instance.
        for (holder in holdersMap.values) {
          holder.users.remove(activity)
        }
      } else {
        markAsNeedlessAllModelsUsedBy(activity)
      }
    }
  }

  fun init(app: Application){
    app.registerActivityLifecycleCallbacks(activityLifecycleCallbacks)
  }

  /**
   * Returns the shared model. If the owner is not an Activity, call markAsNeedless when the model is no longer needed.
   */
  @Suppress("UNCHECKED_CAST")
  @MainThread
  fun <T: ActiveModel>get(clazz: KClass<T>, user: Any): T {
    val className = clazz.qualifiedName ?: throw IllegalStateException("clazz should have name!")
    var modelHolder: StateModelHolder? = holdersMap[className]
    if (modelHolder == null) {
      modelHolder = StateModelHolder(clazz.java.constructors.first().newInstance() as ActiveModel)
      holdersMap[className] = modelHolder
    }
    if (!modelHolder.users.contains(user)) {
      modelHolder.users.add(user)
    }
    return modelHolder.activeModel as T
  }

  @MainThread
  fun markAsNeedless(activeModelUsed: ActiveModel, byUser: Any) {
    val key = activeModelUsed::class.qualifiedName
    holdersMap[key]?.let {
      if (it.users.remove(byUser)) {
        if (it.users.isEmpty()) {
          holdersMap.remove(key)
          it.activeModel.clear()
        }
      }
    }
  }

  /** Drops every model, so the next activity of this process starts with a fresh browser core */
  @MainThread
  fun releaseAll() {
    val models = holdersMap.values.map { it.activeModel }
    holdersMap.clear()
    models.forEach { it.clear() }
  }

  @MainThread
  fun markAsNeedlessAllModelsUsedBy(user: Any) {
    val iterator = holdersMap.iterator()
    while (iterator.hasNext()) {
      val kv = iterator.next()
      if (kv.value.users.remove(user)) {
        if (kv.value.users.isEmpty()) {
          iterator.remove()
          kv.value.activeModel.clear()
        }
      }
    }
  }
}