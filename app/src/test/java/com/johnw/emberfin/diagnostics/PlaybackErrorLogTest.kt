package com.johnw.emberfin.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PlaybackErrorLogTest {
    @get:Rule val folder = TemporaryFolder()

    private fun record(time: Long) = PlaybackErrorRecord(time, "ERROR_CODE_TIMEOUT", "TimeoutException", outcome = ErrorOutcome.SHOWN)

    @Test fun keepsTheLastFiveAcrossRestarts() {
        val file = File(folder.root, "errors.json")
        (1L..7L).forEach { PlaybackErrorLog(file).add(record(it)) }
        assertEquals((3L..7L).map(::record), PlaybackErrorLog(file).recent())
    }

    @Test fun sortsErrorsWrittenOutOfOrder() {
        val log = PlaybackErrorLog(File(folder.root, "errors.json"))
        listOf(2L, 1L, 3L).forEach { log.add(record(it)) }
        assertEquals(listOf(1L, 2L, 3L), log.recent().map { it.timeMs })
    }

    @Test fun aMissingOrBrokenFileIsAnEmptyLog() {
        val file = File(folder.root, "errors.json")
        val log = PlaybackErrorLog(file)
        assertEquals(emptyList<PlaybackErrorRecord>(), log.recent())
        file.writeText("{not json")
        assertEquals(emptyList<PlaybackErrorRecord>(), log.recent())
        log.add(record(1))
        assertEquals(listOf(record(1)), log.recent())
    }

    @Test fun aFolderThatCantBeWrittenDoesNotThrow() {
        PlaybackErrorLog(File(folder.root, "missing/errors.json")).add(record(1))
    }
}
