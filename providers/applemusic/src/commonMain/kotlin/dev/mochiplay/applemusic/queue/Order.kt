package dev.mochiplay.applemusic.queue

import kotlin.random.Random

enum class RepeatMode { OFF, ONE, ALL }

/** Display positions refer to occurrences, not track IDs. Navigation does not move a cursor. */
class Order(var repeat: RepeatMode = RepeatMode.OFF, private val random: Random = Random.Default) {
    var order: List<Int> = emptyList()
        private set
    var shuffle: Boolean = false
        private set

    fun reorder(n: Int, current: Int, shuffle: Boolean) {
        rebuild(n, shuffle) {
            val pinned = current.takeIf { it in indices } ?: 0
            this[pinned] = 0
            this[0] = pinned
            subList(1, size).shuffle(random)
        }
    }

    fun reorderUpcoming(n: Int, prefix: Int, shuffle: Boolean) {
        rebuild(n, shuffle) { subList(prefix.coerceIn(0, size), size).shuffle(random) }
    }

    private fun rebuild(n: Int, shuffle: Boolean, rearrange: MutableList<Int>.() -> Unit) {
        this.shuffle = shuffle
        order = buildList(n.coerceAtLeast(0)) {
            for (i in 0 until n) add(i)
            if (shuffle && isNotEmpty()) rearrange()
        }
    }

    fun indexOf(occurrence: Int) = order.indexOf(occurrence)
    fun occurrence(index: Int) = order.getOrNull(index) ?: -1

    fun step(index: Int, delta: Int): Int {
        if (order.isEmpty()) return -1
        val next = index.toLong() + delta
        if (repeat == RepeatMode.ALL) return next.mod(order.size)
        return if (next in 0L until order.size.toLong()) next.toInt() else -1
    }

    fun autoNext(index: Int): Int = when {
        index !in order.indices -> -1
        repeat == RepeatMode.ONE -> index
        else -> step(index, 1)
    }
}
