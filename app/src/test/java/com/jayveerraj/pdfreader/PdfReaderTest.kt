package com.jayveerraj.pdfreader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RenderSizeTest {
    @Test
    fun smallPageIsDrawnAtTheRequestedWidth() {
        assertEquals(1080, renderWidth(1080, 595, 842))
    }

    @Test
    fun zoomedPageStaysWithinThePixelBudget() {
        val width = renderWidth(5400, 595, 842)
        assertTrue(width < 5400)
        assertTrue(width.toLong() * renderHeight(width, 595, 842) <= MAX_PAGE_PIXELS)
    }

    @Test
    fun extremelyTallPageStillGetsAtLeastOnePixel() {
        val width = renderWidth(1080, 1, 100_000_000)
        assertEquals(1, width)
        assertEquals(100_000_000, renderHeight(width, 1, 100_000_000))
    }
}

class RecentFilesTest {
    @Test
    fun namesWithTabsAndNewLinesSurviveSaving() {
        val files = listOf(
            RecentFile("content://a/1", "Bill\t2026\nfinal.pdf", 4),
            RecentFile("content://a/2", "Notes.pdf", 0),
        )
        assertEquals(
            listOf(
                RecentFile("content://a/1", "Bill 2026 final.pdf", 4),
                RecentFile("content://a/2", "Notes.pdf", 0),
            ),
            RecentFiles.decode(RecentFiles.encode(files)),
        )
    }

    @Test
    fun brokenLinesAreSkipped() {
        assertEquals(
            listOf(RecentFile("content://a/1", "A.pdf", 0)),
            RecentFiles.decode("x\tcontent://a/1\tA.pdf\nonly-one-part\n3\t \tB.pdf"),
        )
    }

    @Test
    fun reopenedFileMovesToTopAndListIsCapped() {
        val files = (1..RecentFiles.MAX).map { RecentFile("content://a/$it", "$it.pdf", 0) }
        val updated = RecentFiles.add(files, RecentFile("content://a/5", "5.pdf", 9))
        assertEquals(RecentFile("content://a/5", "5.pdf", 9), updated.first())
        assertEquals(RecentFiles.MAX, updated.size)
        assertEquals(1, updated.count { it.uri == "content://a/5" })

        val withNew = RecentFiles.add(files, RecentFile("content://b/1", "new.pdf", 0))
        assertEquals(RecentFiles.MAX, withNew.size)
        assertTrue(withNew.none { it.uri == "content://a/${RecentFiles.MAX}" })
    }
}
