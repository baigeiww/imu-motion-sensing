package com.imu.pullup.task

/**
 * All tasks the app offers. Adding a sport = one more [Entry] here plus a [SportTask] class; nothing in the
 * base layer (BLE, camera, storage, export, history) changes.
 */
object TaskRegistry {
    const val PULLUP = "pullup"
    const val FREE = "free"
    const val SQUAT = "squat"
    const val PUSHUP = "pushup"
    const val TABLETENNIS = "tabletennis"

    class Entry(val info: TaskInfo, val factory: () -> SportTask)

    /** Display order on the home screen. Ids must be unique and stable: they are stored in meta.json. */
    val entries: List<Entry> = listOf(
        Entry(PullUpTask.INFO) { PullUpTask() },
        Entry(RecordOnlyTask.FREE_INFO) { RecordOnlyTask(RecordOnlyTask.FREE_INFO) },
        Entry(RecordOnlyTask.SQUAT_INFO) { RecordOnlyTask(RecordOnlyTask.SQUAT_INFO) },
        Entry(RecordOnlyTask.PUSHUP_INFO) { RecordOnlyTask(RecordOnlyTask.PUSHUP_INFO) },
        Entry(RecordOnlyTask.TABLETENNIS_INFO) { RecordOnlyTask(RecordOnlyTask.TABLETENNIS_INFO) },
    )

    /** Used on first launch and for sessions that predate task ids. */
    const val DEFAULT_ID = PULLUP

    val infos: List<TaskInfo> get() = entries.map { it.info }

    fun find(id: String?): Entry? = entries.firstOrNull { it.info.id == id }

    /** Unknown or null ids fall back to the default task, never to null. */
    fun infoOf(id: String?): TaskInfo = (find(id) ?: find(DEFAULT_ID)!!).info

    fun create(id: String?): SportTask = (find(id) ?: find(DEFAULT_ID)!!).factory()
}

/** Remembers the chosen task between launches. [PrefsStore] is SharedPreferences on the phone, a map in tests. */
interface PrefsStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
}

class TaskSelection(private val prefs: PrefsStore) {
    /** The saved choice if it still exists in the registry, else null (first launch / removed task). */
    fun saved(): String? = prefs.getString(KEY)?.takeIf { TaskRegistry.find(it) != null }

    /** Current task id; the default when nothing valid is saved. */
    fun current(): String = saved() ?: TaskRegistry.DEFAULT_ID

    /** Returns false (and saves nothing) for an unknown id. */
    fun select(id: String): Boolean {
        if (TaskRegistry.find(id) == null) return false
        prefs.putString(KEY, id)
        return true
    }

    private companion object {
        const val KEY = "selectedTaskId"
    }
}
