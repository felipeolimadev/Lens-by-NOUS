package com.nous.camera.next.capture

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GuidedSessionPathsTest {
    @get:Rule val temp=TemporaryFolder()
    private fun photo(root: File, version: String, marker: String): File {
        val dir=File(root,"$version/photos").apply { mkdirs() }
        return File(dir,"shot.jpg").apply { writeText(marker) }
    }

    @Test fun freshAndReopenedSessionUseSamePathAndKeepFiles() {
        val root=temp.newFolder()
        val first=GuidedSessionPaths.open(root)
        File(first,"session.json").writeText("existing")
        val second=GuidedSessionPaths.open(root)
        assertEquals(first,second)
        assertEquals("existing",File(second,"session.json").readText())
    }

    @Test fun migratesLatestPhotographedRunAndKeepsOtherArchives() {
        val root=temp.newFolder()
        val old=photo(root,"v20","old")
        photo(root,"v99","new")
        File(root,"v100/attempts").apply { mkdirs() }
        File(root,"v101/attempts").apply { mkdirs() }
        File(root,"v101/attempts/failed.json").writeText("{}")
        val active=GuidedSessionPaths.open(root)
        assertEquals("new",File(active,"photos/shot.jpg").readText())
        assertEquals("old",old.readText())
        assertFalse(File(root,"v99").exists())
        assertTrue(File(root,"v101/attempts/failed.json").exists())
        assertEquals(active,GuidedSessionPaths.open(root))
    }

    @Test fun doesNotReplaceActiveRunWhenNewLegacyDirectoryAppears() {
        val root=temp.newFolder()
        val active=GuidedSessionPaths.open(root)
        File(active,"session.json").writeText("active")
        val archived=photo(root,"v999","archive")
        assertEquals(active,GuidedSessionPaths.open(root))
        assertEquals("active",File(active,"session.json").readText())
        assertTrue(archived.exists())
    }
}
