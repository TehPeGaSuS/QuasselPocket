/*
 * QuasselPocket - Quassel client for Android
 *
 * This program is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 3 as published
 * by the Free Software Foundation.
 */

package de.kuschku.libquassel.session

import de.kuschku.libquassel.protocol.NetworkId
import io.reactivex.Observable
import io.reactivex.disposables.Disposable
import io.reactivex.subjects.BehaviorSubject
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * IRCv3 typing notifications relayed by quassel-qt6 cores (feature "Typing").
 * "active" is shown for 6 s, "paused" for 30 s, "done" or a message from that nick removes it.
 */
class TypingTracker {
  data class Entry(val nick: String, val active: Boolean, val expires: Long)

  private val typing = mutableMapOf<Pair<NetworkId, String>, List<Entry>>()
  private val subject = BehaviorSubject.createDefault(Unit)
  private var timer: Disposable? = null

  private fun key(network: NetworkId, target: String) = network to target.lowercase(Locale.ROOT)

  @Synchronized
  fun notification(network: NetworkId, target: String, nick: String, state: String) {
    val k = key(network, target)
    val entries = typing[k].orEmpty().filterNot { it.nick.equals(nick, ignoreCase = true) }.toMutableList()
    if (state == "active" || state == "paused") {
      val active = state == "active"
      entries += Entry(nick, active, System.currentTimeMillis() + if (active) 6_000 else 30_000)
      if (timer == null)
        timer = Observable.interval(1, TimeUnit.SECONDS).subscribe { expire() }
    }
    if (entries.isEmpty()) typing.remove(k) else typing[k] = entries
    subject.onNext(Unit)
  }

  fun messageFrom(network: NetworkId, target: String, nick: String) {
    if (typing.containsKey(key(network, target)))
      notification(network, target, nick, "done")
  }

  @Synchronized
  private fun expire() {
    val now = System.currentTimeMillis()
    var changed = false
    for (k in typing.keys.toList()) {
      val left = typing[k].orEmpty().filter { it.expires > now }
      if (left.size != typing[k]?.size) {
        changed = true
        if (left.isEmpty()) typing.remove(k) else typing[k] = left
      }
    }
    if (typing.isEmpty()) {
      timer?.dispose()
      timer = null
    }
    if (changed) subject.onNext(Unit)
  }

  @Synchronized
  fun clear() {
    typing.clear()
    timer?.dispose()
    timer = null
    subject.onNext(Unit)
  }

  @Synchronized
  fun typing(network: NetworkId, target: String): List<Entry> = typing[key(network, target)].orEmpty()

  fun liveTyping(network: NetworkId, target: String): Observable<List<Entry>> =
    subject.map { typing(network, target) }.distinctUntilChanged()
}
