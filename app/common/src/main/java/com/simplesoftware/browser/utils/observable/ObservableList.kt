package com.simplesoftware.browser.utils.observable

import android.os.Build.VERSION_CODES
import androidx.annotation.RequiresApi
import java.util.*
import java.util.function.Predicate
import java.util.function.UnaryOperator
import kotlin.collections.ArrayList

typealias ListChangeObserver<T> = (ObservableList<T>) -> Unit

class ObservableList<T>(): ArrayList<T>(), Subscribable<ListChangeObserver<T>> {
  override val observers = ArrayList<ListChangeObserver<T>>()

  private fun notifyChanged() {
    notifyObservers()
  }

  override fun notifyObservers() {
    for (observer in observers) {
      observer(this)
    }
  }

  override fun notifyObserver(observer: ListChangeObserver<T>) {
    observer(this)
  }

  override fun add(element: T): Boolean {
    val result = super.add(element)
    if (result) notifyChanged()
    return result
  }

  override fun add(index: Int, element: T) {
    super.add(index, element)
    notifyChanged()
  }

  override fun addAll(elements: Collection<T>): Boolean {
    val result = super.addAll(elements)
    if (result) notifyChanged()
    return result
  }

  override fun addAll(index: Int, elements: Collection<T>): Boolean {
    val result = super.addAll(index, elements)
    if (result) notifyChanged()
    return result
  }

  override fun clear() {
    if (isEmpty()) return
    super.clear()
    notifyChanged()
  }

  override fun remove(element: T): Boolean {
    val result = super.remove(element)
    if (result) notifyChanged()
    return result
  }

  override fun removeAll(elements: Collection<T>): Boolean {
    val result = super.removeAll(elements)
    if (result) notifyChanged()
    return result
  }

  override fun retainAll(elements: Collection<T>): Boolean {
    val result = super.retainAll(elements)
    if (result) notifyChanged()
    return result
  }

  @RequiresApi(VERSION_CODES.N)
  override fun removeIf(filter: Predicate<in T>): Boolean {
    val result = super.removeIf(filter)
    if (result) notifyChanged()
    return result
  }

  override fun removeAt(index: Int): T {
    val result = super.removeAt(index)
    notifyChanged()
    return result
  }

  override fun set(index: Int, element: T): T {
    val result = super.set(index, element)
    if (result != element) notifyChanged()
    return result
  }

  @RequiresApi(VERSION_CODES.N)
  override fun replaceAll(operator: UnaryOperator<T>) {
    if (isEmpty()) return
    super.replaceAll(operator)
    notifyChanged()
  }

  override fun removeRange(fromIndex: Int, toIndex: Int) {
    if (fromIndex == toIndex) return
    super.removeRange(fromIndex, toIndex)
    notifyChanged()
  }

  fun swap(i: Int, j: Int) {
    if (i == j) return
    super.set(i, super.set(j, super.get(i)))
    notifyChanged()
  }

  /** Moves the element at [from] to [to], with one notification */
  fun move(from: Int, to: Int) {
    if (from == to) return
    super.add(to, super.removeAt(from))
    notifyChanged()
  }

  fun replaceAll(elements: Collection<T>): Boolean {
    if (isEmpty() && elements.isEmpty()) return false
    super.clear()
    val result = super.addAll(elements)
    notifyChanged()
    return result
  }
}