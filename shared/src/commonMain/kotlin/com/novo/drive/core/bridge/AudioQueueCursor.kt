package com.novo.drive.core.bridge

import kotlin.random.Random

/**
 * Deterministic queue/shuffle cursor shared across Android, Desktop, and fallback MediaBridge engines.
 * Tracks a shuffle permutation so Repeat-Off terminates cleanly after every shuffled track plays once.
 */
class AudioQueueCursor(
    private val random: Random = Random.Default,
    private val wrapManualSkip: Boolean = false
) {
    sealed interface NextOutcome {
        data class PlayTrack(val index: Int) : NextOutcome
        data object ReplayCurrent : NextOutcome
        data object StopAtEnd : NextOutcome
    }

    private var items: List<AudioTrackItem> = emptyList()
    private var shuffleOrder: List<Int> = emptyList()
    private var shufflePos: Int = 0

    var isShuffleEnabled: Boolean = false
        private set

    var repeatMode: Int = 0
        private set

    fun setQueue(newItems: List<AudioTrackItem>, startIndex: Int) {
        items = newItems
        if (isShuffleEnabled) {
            rebuildShuffleOrder(anchorIndex = startIndex.takeIf { it in items.indices })
        } else {
            shuffleOrder = emptyList()
            shufflePos = 0
        }
    }

    fun setShuffle(enabled: Boolean, currentFileId: String?) {
        isShuffleEnabled = enabled
        if (enabled) {
            val anchor = currentFileId?.let { id -> items.indexOfFirst { it.fileId == id } }
                ?.takeIf { it in items.indices }
            rebuildShuffleOrder(anchorIndex = anchor)
        } else {
            shuffleOrder = emptyList()
            shufflePos = 0
        }
    }

    fun setRepeatMode(mode: Int) {
        repeatMode = mode.mod(3)
    }

    fun next(currentFileId: String?, fromTrackEnd: Boolean): NextOutcome? {
        if (items.isEmpty()) return null
        if (fromTrackEnd && repeatMode == 2) return NextOutcome.ReplayCurrent

        val currentIdx = currentFileId?.let { id -> items.indexOfFirst { it.fileId == id } } ?: -1

        if (isShuffleEnabled) {
            ensureShuffleSynced(currentIdx)
            val nextPos = shufflePos + 1
            return if (nextPos < shuffleOrder.size) {
                shufflePos = nextPos
                NextOutcome.PlayTrack(shuffleOrder[nextPos])
            } else if (repeatMode == 1 || (!fromTrackEnd && wrapManualSkip)) {
                val lastPlayed = shuffleOrder.lastOrNull()
                rebuildShuffleOrder(anchorIndex = null, avoidFirst = lastPlayed)
                shufflePos = 0
                NextOutcome.PlayTrack(shuffleOrder[0])
            } else {
                NextOutcome.StopAtEnd
            }
        }

        val nextIdx = currentIdx + 1
        return if (nextIdx in items.indices) {
            NextOutcome.PlayTrack(nextIdx)
        } else if (repeatMode == 1 || (!fromTrackEnd && wrapManualSkip)) {
            NextOutcome.PlayTrack(0)
        } else {
            NextOutcome.StopAtEnd
        }
    }

    fun previousIndex(currentFileId: String?): Int? {
        if (items.isEmpty()) return null
        val currentIdx = currentFileId?.let { id -> items.indexOfFirst { it.fileId == id } } ?: -1

        if (isShuffleEnabled) {
            ensureShuffleSynced(currentIdx)
            return if (shufflePos > 0) {
                shufflePos -= 1
                shuffleOrder[shufflePos]
            } else if (repeatMode == 1 || wrapManualSkip) {
                shufflePos = shuffleOrder.lastIndex
                shuffleOrder[shufflePos]
            } else {
                shuffleOrder.firstOrNull()
            }
        }

        return when {
            currentIdx > 0 -> currentIdx - 1
            repeatMode == 1 || wrapManualSkip -> items.lastIndex
            else -> 0
        }
    }

    private fun ensureShuffleSynced(currentIdx: Int) {
        if (shuffleOrder.size != items.size) {
            rebuildShuffleOrder(anchorIndex = currentIdx.takeIf { it in items.indices })
            return
        }
        if (currentIdx in items.indices && shuffleOrder.getOrNull(shufflePos) != currentIdx) {
            val found = shuffleOrder.indexOf(currentIdx)
            if (found >= 0) shufflePos = found
        }
    }

    private fun rebuildShuffleOrder(anchorIndex: Int?, avoidFirst: Int? = null) {
        if (items.isEmpty()) {
            shuffleOrder = emptyList()
            shufflePos = 0
            return
        }
        val remaining = items.indices.filter { it != anchorIndex }.shuffled(random).toMutableList()
        if (anchorIndex == null && avoidFirst != null && remaining.size > 1 && remaining.first() == avoidFirst) {
            val swapIdx = 1
            val tmp = remaining[0]
            remaining[0] = remaining[swapIdx]
            remaining[swapIdx] = tmp
        }
        shuffleOrder = if (anchorIndex != null && anchorIndex in items.indices) {
            listOf(anchorIndex) + remaining
        } else {
            remaining
        }
        shufflePos = 0
    }
}
