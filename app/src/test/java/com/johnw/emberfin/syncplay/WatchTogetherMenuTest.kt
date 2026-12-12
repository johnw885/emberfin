package com.johnw.emberfin.syncplay

import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.GroupInfoDto
import org.jellyfin.sdk.model.api.GroupStateType
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime

class WatchTogetherMenuTest {
    private val g = GroupInfoDto(UUID(0, 1), "Movie night", GroupStateType.IDLE, listOf("a", "b"), LocalDateTime.of(2026, 12, 12, 20, 0))

    @Test fun outsideAGroup() {
        val c = WatchTogetherMenu.choices(null, listOf(g))
        assertEquals(listOf("Join Movie night (2 people)", "Start a group", "Cancel"), c.map { it.first })
        assertEquals(WatchTogetherMenu.Choice.Join(g), c[0].second)
        assertEquals("Watch together", WatchTogetherMenu.buttonLabel(null))
    }

    @Test fun inAGroup() {
        val mine = SyncGroup(UUID(0, 1), "Movie night", listOf("a"))
        assertEquals(listOf("Leave Movie night", "Cancel"), WatchTogetherMenu.choices(mine, listOf(g)).map { it.first })
        assertEquals("Together: 1 person", WatchTogetherMenu.buttonLabel(mine))
    }
}
