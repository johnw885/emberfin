package com.johnw.emberfin.data

import org.jellyfin.sdk.model.api.BaseItemDto
import java.time.LocalDateTime

/**
 * What a series' Play button plays. The server's Next Up follows the last episode watched to the
 * end, so it never returns an earlier episode left half-watched since then (even with
 * `enableResumable`). The half-watched episode wins when it was played more recently than the
 * episode Next Up follows (or Next Up has nothing). Pure, so it's unit-tested.
 */
object SeriesPlayTarget {
    /**
     * [resumable]: the series' most recently played episode with a resume point. [nextUp]: the
     * server's next episode. [lastFinished]: the series' episode finished most recently (what
     * [nextUp] follows on from).
     */
    fun choose(resumable: BaseItemDto?, nextUp: BaseItemDto?, lastFinished: BaseItemDto?): BaseItemDto? {
        if (resumable == null) return nextUp
        if (nextUp == null || nextUp.id == resumable.id) return resumable
        val resumedAt = resumable.userData?.lastPlayedDate ?: return nextUp
        val nextUpAt = latest(nextUp.userData?.lastPlayedDate, lastFinished?.userData?.lastPlayedDate) ?: return resumable
        return if (resumedAt >= nextUpAt) resumable else nextUp
    }

    private fun latest(a: LocalDateTime?, b: LocalDateTime?): LocalDateTime? = when {
        a == null -> b
        b == null -> a
        else -> maxOf(a, b)
    }
}
