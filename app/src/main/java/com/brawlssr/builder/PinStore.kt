package com.brawlssr.builder

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/** Pinned repositories, branches and files/folders, kept on the device. Reading [version] makes Compose re-read pins. */
object PinStore {
    private var prefs: android.content.SharedPreferences? = null
    var version by mutableIntStateOf(0)
        private set

    private fun p(context: Context) = prefs ?: context.applicationContext.getSharedPreferences("pins", Context.MODE_PRIVATE).also { prefs = it }

    private fun all(context: Context, kind: String): Set<String> = p(context).getStringSet(kind, emptySet()).orEmpty()

    fun has(context: Context, kind: String, key: String): Boolean { version; return key in all(context, kind) }

    fun toggle(context: Context, kind: String, key: String) {
        val set = all(context, kind).toMutableSet()
        if (!set.add(key)) set.remove(key)
        p(context).edit().putStringSet(kind, set).apply()
        version++
    }

    fun list(context: Context, kind: String): List<String> { version; return all(context, kind).sorted() }

    const val REPO = "repo"
    const val BRANCH = "branch"
    const val FILE = "file"

    fun branchKey(repo: String, branch: String) = "$repo|$branch"
    /** path ending with "/" marks a folder. */
    fun fileKey(repo: String, branch: String, path: String, isDir: Boolean) = "$repo|$branch|$path|${if (isDir) "d" else "f"}"
}
