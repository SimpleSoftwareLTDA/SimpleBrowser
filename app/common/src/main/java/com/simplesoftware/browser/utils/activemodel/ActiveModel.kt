package com.simplesoftware.browser.utils.activemodel

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * Shared model held by ActiveModelsRepository. Unlike an activity ViewModel, it can be used by
 * services and by other models, and it survives activity switches. A non-activity owner must call
 * ActiveModelsRepository.markAsNeedless when it no longer needs the model.
 */
abstract class ActiveModel {
  @Volatile
  private var _modelScope: CoroutineScope? = null
  val modelScope: CoroutineScope
    get() = _modelScope ?: synchronized(this) {
      _modelScope ?: CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also {
        _modelScope = it
      }
    }

  final fun clear() {
    val scope = synchronized(this) {
      _modelScope.also { _modelScope = null }
    }
    scope?.cancel()
    onClear()
  }

  open fun onClear() {}
}