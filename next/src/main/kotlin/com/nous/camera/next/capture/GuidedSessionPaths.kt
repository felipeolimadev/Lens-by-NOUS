package com.nous.camera.next.capture

import java.io.File

/** Persistent path is protocol-versioned, not APK-versioned. Call under the store lock. */
internal object GuidedSessionPaths {
    val legacyName=Regex("v[0-9]+")
    fun open(parent: File): File {
        check(parent.isDirectory || parent.mkdirs())
        val active=File(parent,"active-v1")
        if (active.exists()) {
            check(active.isDirectory)
            return active
        }
        val candidates=parent.listFiles().orEmpty().filter { it.isDirectory && legacyName.matches(it.name) }
        fun hasPhotos(dir: File)=File(dir,"photos").listFiles().orEmpty().any {
            it.isFile && it.name.endsWith(".jpg") && it.length()>0
        }
        val populated=candidates.filter { dir ->
            hasPhotos(dir) || File(dir,"attempts").listFiles().orEmpty().any { it.name.endsWith(".json") } ||
                File(dir,"checks.json").isFile
        }
        // Prefer the newest run that actually contains photos, not an empty new APK run.
        val previous=populated.maxWithOrNull(compareBy<File> { hasPhotos(it) }
            .thenBy { it.name.drop(1).toLongOrNull() ?: 0L })
        if(previous!=null) check(previous.renameTo(active)) { "guided_migration_failed" }
        else check(active.mkdirs())
        return active
    }
}
