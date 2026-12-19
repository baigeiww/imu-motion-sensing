package com.imu.pullup.task

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class TaskRegistryTest {
    private class MapPrefs : PrefsStore {
        val m = HashMap<String, String>()
        override fun getString(key: String) = m[key]
        override fun putString(key: String, value: String) { m[key] = value }
    }

    @Test
    fun idsAreUniqueStableAndListedInOrder() {
        val ids = TaskRegistry.infos.map { it.id }
        assertEquals(listOf("pullup", "free", "squat", "pushup", "tabletennis"), ids)
        assertEquals(ids.size, ids.toSet().size)
        for (e in TaskRegistry.entries) assertEquals(e.info.id, e.factory().info.id, "factory/info mismatch")
    }

    @Test
    fun stubsAreHonestlyLabelled() {
        val squat = TaskRegistry.infoOf("squat")
        assertFalse(squat.implemented)
        assertEquals("未实现", squat.statusLabel)
        assertTrue(TaskRegistry.infoOf("pullup").implemented && TaskRegistry.infoOf("free").implemented)
        assertTrue(TaskRegistry.infoOf("pullup").supportsDemo && TaskRegistry.infoOf("pullup").supportsReplay)
        assertFalse(TaskRegistry.infoOf("free").supportsReplay)
    }

    @Test
    fun unknownOrMissingIdFallsBackToPullUp() {
        assertEquals("pullup", TaskRegistry.infoOf(null).id)
        assertEquals("pullup", TaskRegistry.infoOf("rowing").id)
        assertNull(TaskRegistry.find("rowing"))
        assertEquals("pullup", TaskRegistry.create("rowing").info.id)
    }

    @Test
    fun everySessionGetsANewTaskInstance() {
        assertNotSame(TaskRegistry.create("pullup"), TaskRegistry.create("pullup"))
    }

    @Test
    fun selectionPersistsAndRejectsUnknownIds() {
        val prefs = MapPrefs()
        val sel = TaskSelection(prefs)
        assertNull(sel.saved())
        assertEquals("pullup", sel.current())
        assertTrue(sel.select("free"))
        assertEquals("free", TaskSelection(prefs).current()) // a new instance = a new launch
        assertFalse(sel.select("rowing"))
        assertEquals("free", sel.current())
        prefs.m["selectedTaskId"] = "removed_task"
        assertNull(sel.saved())
        assertEquals("pullup", sel.current())
    }

    @Test
    fun recordOnlyTasksSkipSkeletonAndAsk60FpsButPullUpIsUnchanged() {
        for (id in listOf("free", "squat", "pushup", "tabletennis")) {
            val i = TaskRegistry.infoOf(id)
            assertFalse(i.usesPose, id); assertEquals(60, i.captureFps, id)
        }
        val p = TaskRegistry.infoOf("pullup")
        assertTrue(p.usesPose); assertEquals(0, p.captureFps)
    }
}
