package com.johnw.emberfin.player

import android.view.KeyEvent as AndroidKey

/** Finding one's way in a title's chapters (sorted by start). Pure, so it's unit-tested. */
object ChapterNav {
    /** A jump can land a little before the chapter's start (an audio delay moves the clock): that counts as in it. */
    private const val EARLY_MS = 1_000L

    /** Previous this far into a chapter goes back to its start; sooner, to the chapter before. */
    const val RESTART_AFTER_MS = 5_000L

    /** Ticks closer together than this share of the seek bar would run into each other. */
    private const val MIN_TICK_GAP = 0.008f

    private fun lastStarted(chapters: List<Chapter>, positionMs: Long): Int =
        chapters.indexOfLast { it.startMs <= positionMs + EARLY_MS }

    /** The chapter at [positionMs]; the first one when it hasn't started yet. */
    fun indexAt(chapters: List<Chapter>, positionMs: Long): Int = lastStarted(chapters, positionMs).coerceAtLeast(0)

    /** Where the next chapter starts, null in the last one. */
    fun next(chapters: List<Chapter>, positionMs: Long): Long? = chapters.getOrNull(lastStarted(chapters, positionMs) + 1)?.startMs

    /** Where this chapter starts, or the one before it when this one has only just begun. */
    fun previous(chapters: List<Chapter>, positionMs: Long): Long {
        val i = lastStarted(chapters, positionMs)
        val start = chapters.getOrNull(i)?.startMs ?: return 0L
        return if (positionMs - start > RESTART_AFTER_MS) start else chapters.getOrNull(i - 1)?.startMs ?: 0L
    }

    /** Where a channel key goes from [positionMs]: up is the next chapter, down the previous. Null: nowhere. */
    fun jump(code: Int, chapters: List<Chapter>, positionMs: Long): Long? = when {
        chapters.isEmpty() -> null
        code == AndroidKey.KEYCODE_CHANNEL_UP -> next(chapters, positionMs)
        code == AndroidKey.KEYCODE_CHANNEL_DOWN -> previous(chapters, positionMs)
        else -> null
    }

    /** Whether spoiler-free mode ([spoilerFree]) keeps chapter [index] hidden while [current] plays. */
    fun hides(index: Int, current: Int, spoilerFree: Boolean): Boolean = spoilerFree && index > current

    /** A chapter's name, or only its number while it's hidden. */
    fun name(chapters: List<Chapter>, index: Int, current: Int, spoilerFree: Boolean): String? = chapters.getOrNull(index)?.let {
        if (hides(index, current, spoilerFree)) "Chapter ${index + 1}" else it.name
    }

    /** Where on the seek bar (0…1) chapters begin, without the bar's own ends. */
    fun ticks(chapters: List<Chapter>, durationMs: Long): List<Float> {
        if (durationMs <= 0) return emptyList()
        var last = 0f
        return chapters.map { it.startMs.toFloat() / durationMs }.filter { at ->
            (at - last >= MIN_TICK_GAP && at <= 1f - MIN_TICK_GAP).also { if (it) last = at }
        }
    }
}

/** A key press while the Chapters drawer is open. */
internal fun onChaptersKey(code: Int, focus: Int, count: Int, onMove: (Int) -> Unit, onPick: (Int) -> Unit) {
    if (count <= 0) return
    when (code) {
        AndroidKey.KEYCODE_DPAD_LEFT -> onMove((focus - 1).coerceAtLeast(0))
        AndroidKey.KEYCODE_DPAD_RIGHT -> onMove((focus + 1).coerceAtMost(count - 1))
        in OK_KEYS -> onPick(focus)
    }
}
