package com.meridian.watch.notifications

/** A forwarded notification that can be answered. [T] is whatever is needed to send the answer. */
internal class ReplyCandidate<T>(val key: String, val sender: String, val target: T)

/**
 * Picks the notification that a reply from the watch belongs to. The watch names at most a sender,
 * never a notification, so an ambiguous reply is refused instead of risking the wrong recipient.
 */
internal class ReplyRouter<T> {
    private val candidates = LinkedHashMap<String, ReplyCandidate<T>>()

    @Synchronized
    fun add(candidate: ReplyCandidate<T>) {
        candidates.remove(candidate.key)
        candidates[candidate.key] = candidate
    }

    @Synchronized
    fun remove(key: String) {
        candidates.remove(key)
    }

    @Synchronized
    fun clear() = candidates.clear()

    @Synchronized
    fun find(contact: String?): ReplyCandidate<T>? {
        if (contact.isNullOrBlank()) return candidates.values.singleOrNull()
        return candidates.values.filter { it.sender.trim().equals(contact.trim(), ignoreCase = true) }.singleOrNull()
    }
}
