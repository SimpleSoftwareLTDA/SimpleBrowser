package com.simplesoftware.browser.utils.observable

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import java.util.WeakHashMap
import kotlin.reflect.KProperty

/**
 * Tracks [LifecycleEventObserver]s registered by [Subscribable.subscribe] so
 * [Subscribable.unsubscribe] also removes them and prevents detached observers from re-subscribing.
 */
private val lifecycleBindings =
    WeakHashMap<Subscribable<*>, MutableMap<Any, MutableList<Pair<Lifecycle, LifecycleEventObserver>>>>()

private fun addLifecycleBinding(
    subscribable: Subscribable<*>,
    observer: Any,
    lifecycle: Lifecycle,
    lifecycleObserver: LifecycleEventObserver,
) {
    synchronized(lifecycleBindings) {
        val byObserver = lifecycleBindings.getOrPut(subscribable) { HashMap() }
        byObserver.getOrPut(observer) { ArrayList(1) }.add(lifecycle to lifecycleObserver)
    }
}

private fun removeLifecycleBindings(subscribable: Subscribable<*>, observer: Any) {
    val toRemove = synchronized(lifecycleBindings) {
        val byObserver = lifecycleBindings[subscribable] ?: return
        val list = byObserver.remove(observer) ?: return
        if (byObserver.isEmpty()) lifecycleBindings.remove(subscribable)
        list
    }
    for ((lifecycle, lifecycleObserver) in toRemove) {
        lifecycle.removeObserver(lifecycleObserver)
    }
}

/**
 * Just simple and more convenient replacement of java.util.Observable/Observer
 * to implement observer pattern
 */

interface Subscribable<O> {
    val observers: ArrayList<O>
    fun subscribe(observer: O, notifyOnSubscribe: Boolean = true) {
        if (!observers.contains(observer)) {
            observers.add(observer)
            if (notifyOnSubscribe) {
                notifyObserver(observer)
            }
        }
    }

    fun subscribe(lifecycleOwner: LifecycleOwner, observer: O) {
        subscribe(lifecycleOwner.lifecycle, true, observer)
    }

    fun subscribe(lifecycleOwner: LifecycleOwner, notifyOnSubscribe: Boolean = true, observer: O) {
        subscribe(lifecycleOwner.lifecycle, notifyOnSubscribe, observer)
    }

    fun subscribe(lifecycle: Lifecycle, observer: O) {
        subscribe(lifecycle, true, observer)
    }

    fun subscribe(lifecycle: Lifecycle, notifyOnSubscribe: Boolean = true, observer: O) {
        val lifecycleObserver = object : LifecycleEventObserver {
            override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                when (source.lifecycle.currentState) {
                    Lifecycle.State.INITIALIZED, Lifecycle.State.CREATED -> {
                        observers.remove(observer)
                    }
                    Lifecycle.State.RESUMED -> {
                        subscribe(observer, notifyOnSubscribe)
                    }
                    Lifecycle.State.STARTED -> {
                        observers.remove(observer)
                    }
                    Lifecycle.State.DESTROYED -> {
                        if (observer != null) {
                            removeLifecycleBindings(this@Subscribable, observer)
                        } else {
                            lifecycle.removeObserver(this)
                        }
                        observers.remove(observer)
                    }
                }
            }
        }
        if (observer != null) {
            addLifecycleBinding(this, observer, lifecycle, lifecycleObserver)
        }
        lifecycle.addObserver(lifecycleObserver)
    }

    fun unsubscribe(observer: O) {
        if (observer != null) {
            removeLifecycleBindings(this, observer)
        }
        observers.remove(observer)
    }

    fun notifyObservers() {
        for (observer in observers) {
            notifyObserver(observer)
        }
    }

    fun notifyObserver(observer: O)
}

typealias ValueObserver<T> = (value: T) -> Unit

open class ObservableValue<T>(default: T) : Subscribable<ValueObserver<T>> {
    open var value: T = default
        set(value) {
            if (field == value) return
            field = value
            notifyObservers()
        }

    override val observers = ArrayList<ValueObserver<T>>()

    override fun notifyObservers() {
        //observers can be removed during iteration
        for (i in observers.size - 1 downTo 0) {
            observers[i](value)
        }
    }

    override fun notifyObserver(observer: ValueObserver<T>) {
        observer(value)
    }

    operator fun getValue(thisRef: Any, prop: KProperty<*>): T = this.value
    operator fun setValue(thisRef: Any, prop: KProperty<*>, value: T) {this.value = value}
}

typealias EventObserver = () -> Unit

class EventSource: Subscribable<EventObserver> {
    override val observers = ArrayList<EventObserver>()
    
    var wasEmitted: Boolean = false

    fun emit() {
        wasEmitted = true
        notifyObservers()
    }

    override fun notifyObservers() {
        if (!wasEmitted) return
        for (i in observers.size - 1 downTo 0) {
            observers[i]()
        }
    }

    override fun notifyObserver(observer: EventObserver) {
        if (!wasEmitted) return
        observer()
    }
}

typealias ParameterizedEventObserver<T> = (T) -> Unit

class ParameterizedEventSource<T>: Subscribable<ParameterizedEventObserver<T>> {
    override val observers = ArrayList<ParameterizedEventObserver<T>>()
    var lastEvent: T? = null
    
    fun emit(event: T) {
        lastEvent = event
        notifyObservers()
    }

    override fun notifyObservers() {
        val event = lastEvent ?: return
        for (i in observers.size - 1 downTo 0) {
            observers[i](event)
        }
    }

    override fun notifyObserver(observer: ParameterizedEventObserver<T>) {
        val event = lastEvent ?: return
        observer(event)
    }
}