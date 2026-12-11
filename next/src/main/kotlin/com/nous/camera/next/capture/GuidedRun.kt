package com.nous.camera.next.capture

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.os.Debug
import android.os.PowerManager
import android.os.SystemClock
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Private, resumable diagnostic session. Capture provenance survives APK updates. */
internal class GuidedRun private constructor(private val app: Context, private val root: File,
    private val versionCode: Long, private val versionName: String) {
    private val rowsDir = File(root,"attempts")
    private val photosDir = File(root,"photos")
    private val eventsFile = File(root,"events.json")
    private val checksFile = File(root,"checks.json")
    private val metaFile = File(root,"session.json")
    private val meta: JSONObject = synchronized(lock) {
            check(rowsDir.isDirectory || rowsDir.mkdirs())
            check(photosDir.isDirectory || photosDir.mkdirs())
            if (!metaFile.exists()) write(metaFile,JSONObject().put("run_id",UUID.randomUUID().toString())
                .put("started_epoch_ms",System.currentTimeMillis()).put("version_code",versionCode)
                .put("version_name",versionName).put("package",app.packageName))
            read(metaFile)
    }

    data class Progress(val saved: Int, val scenes: Int, val attempts: Int, val next: GuidedProtocol.Step?,
        val checks: Map<String,String>, val bytes: Long, val photos: List<LabPhoto>)
    val changes = revision.asStateFlow()
    private fun read(file: File): JSONObject = JSONObject(AtomicFile(file).readFully().toString(Charsets.UTF_8))
    private fun write(file: File, value: JSONObject) {
        val a = AtomicFile(file)
        val stream = a.startWrite()
        try { stream.write(value.toString(2).toByteArray(Charsets.UTF_8)); a.finishWrite(stream) }
        catch (e: Exception) { a.failWrite(stream); throw e }
    }
    private fun rows() = rowsDir.listFiles().orEmpty().filter { it.name.endsWith(".json") }
        .map { file ->
            val row = read(file)
            // Pre-save journal is written before the JPEG. Recover only timestamp-matched,
            // readable originals, never manufacture timing or resource measurements.
            if (row.optString("status") == "saving" && row.optBoolean("timestamp_match") && linked(row) != null) {
                inspectJpeg(row)
                if (row.optBoolean("jpeg_header_readable")) {
                    row.put("status","saved").put("recovered_after_interruption",true)
                    write(file,row)
                }
            }
            if (!row.has("capture_version_code")) {
                row.put("capture_version_code",meta.optLong("version_code"))
                    .put("capture_version_name",meta.optString("version_name"))
            }
            row
        }.sortedBy { it.optLong("finished_epoch_ms") }
    private fun linked(row: JSONObject): File? {
        val id = row.optString("attempt_id")
        if (!id.matches(ID)) return null
        val f=File(photosDir,"$id.jpg")
        return f.takeIf { it.isFile && it.length()>0 && it.length()==row.optLong("jpeg_bytes") }
    }
    private fun valid(row: JSONObject): Boolean =
        row.optString("status") == "saved" && row.optBoolean("timestamp_match") &&
            row.optBoolean("jpeg_header_readable") && linked(row) != null
    private fun saved(rows: List<JSONObject>) = rows.filter(::valid).map { it.optString("guided_step") }.toSet()
    private fun checkValues(): Map<String,String> {
        if (!checksFile.exists()) return emptyMap()
        val obj=read(checksFile)
        return GuidedProtocol.checks.mapNotNull { c -> obj.optString(c.id).takeIf { it in setOf("pass","fail","skipped") }?.let { c.id to it } }.toMap()
    }
    fun progress(): Progress = synchronized(lock) {
        val r=rows()
        val saved=saved(r)
        Progress(GuidedProtocol.steps.count { it.id in saved },GuidedProtocol.steps.count { !it.stress && it.id in saved },
            r.size,GuidedProtocol.next(saved),checkValues(),usedBytes(),gallery(r))
    }
    private fun unlinkedPhotos(rows: List<JSONObject>): List<File> {
        val linkedNames = rows.mapNotNull(::linked).map { it.name }.toSet()
        return photosDir.listFiles().orEmpty().filter {
            it.isFile && it.length() > 0 && it.name.endsWith(".jpg") &&
                ID.matches(it.name.removeSuffix(".jpg")) && it.name !in linkedNames
        }
    }
    private fun gallery(rows: List<JSONObject>): List<LabPhoto> {
        val current = rows.mapNotNull { row ->
            linked(row)?.let { file ->
                val step = row.optString("guided_step")
                val index = GuidedProtocol.steps.indexOfFirst { it.id == step }
                val title = if (index >= 0) "Foto ${index+1}" else "Captura extra"
                LabPhoto(Uri.fromFile(file), title + if (valid(row)) " · verificada" else " · não verificada", file.lastModified())
            }
        }
        val unlinked = unlinkedPhotos(rows).map {
            LabPhoto(Uri.fromFile(it),"Sem registro técnico",it.lastModified())
        }
        // Older, separately isolated runs remain on disk and are visible as archives.
        // They do not silently contribute to the active protocol or its evidence ZIP.
        val archived = root.parentFile?.listFiles().orEmpty().filter { it.isDirectory && LEGACY.matches(it.name) }
            .flatMap { dir -> File(dir,"photos").listFiles().orEmpty().filter { it.isFile && it.length()>0 &&
                it.name.endsWith(".jpg") && ID.matches(it.name.removeSuffix(".jpg")) }.map {
                LabPhoto(Uri.fromFile(it),"Arquivo ${dir.name}",it.lastModified())
            } }
        return (current + unlinked + archived).sortedByDescending { it.timestamp }
    }
    private fun usedBytes(): Long = photosDir.listFiles().orEmpty().sumOf { it.length() }
    fun admission(step: String): String? = synchronized(lock) {
        val r=rows()
        when {
            r.size >= MAX_ATTEMPTS -> "guided_attempt_limit"
            step != "interrupt_extra" && GuidedProtocol.next(saved(r))?.id != step -> "guided_step_changed"
            step == "interrupt_extra" && saved(r).size < 20 -> "guided_finish_scenes_first"
            usedBytes() >= MAX_BYTES || root.usableSpace < RESERVE -> "guided_storage_limit"
            thermal() >= PowerManager.THERMAL_STATUS_SEVERE -> "guided_thermal_limit"
            else -> null
        }
    }
    fun save(attempt: String, bytes: ByteArray, evidence: JSONObject) = synchronized(lock) {
        require(attempt.matches(ID))
        require(bytes.size >= 4 && bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte())
        check(usedBytes()+bytes.size <= MAX_BYTES && root.usableSpace >= RESERVE+bytes.size) { "guided_storage_limit" }
        val file=File(photosDir,"$attempt.jpg")
        check(!file.exists())
        val journal = File(rowsDir,"$attempt.json")
        check(!journal.exists())
        evidence.put("status","saving").put("capture_version_code",versionCode)
            .put("capture_version_name",versionName).put("finished_epoch_ms",System.currentTimeMillis())
        write(journal,evidence)
        val atomic=AtomicFile(file)
        val stream=atomic.startWrite()
        try { stream.write(bytes); atomic.finishWrite(stream) }
        catch(e:Exception) { atomic.failWrite(stream); throw e }
    }
    fun record(row: JSONObject) = synchronized(lock) {
        val id=row.getString("attempt_id")
        require(id.matches(ID))
        val destination = File(rowsDir,"$id.json")
        check(destination.exists() || rowsDir.listFiles().orEmpty().count { it.name.endsWith(".json") } < MAX_ATTEMPTS)
        row.put("finished_epoch_ms",System.currentTimeMillis())
        row.put("capture_version_code",versionCode).put("capture_version_name",versionName)
        row.put("resources_after",metrics())
        inspectJpeg(row)
        write(destination,row)
        revision.value++
        valid(row)
    }
    private fun inspectJpeg(row: JSONObject) {
        val jpeg=linked(row)
        if(jpeg!=null) {
            val options=BitmapFactory.Options().apply { inJustDecodeBounds=true }
            runCatching { BitmapFactory.decodeFile(jpeg.absolutePath,options) }
            row.put("jpeg_header_readable",options.outWidth>0 && options.outHeight>0)
                .put("encoded_width",options.outWidth).put("encoded_height",options.outHeight)
            row.put("exif_orientation",runCatching { ExifInterface(jpeg.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION,0) }.getOrDefault(0))
        }
    }
    fun mark(id: String, status: String) = synchronized(lock) {
        require(GuidedProtocol.checks.any { it.id == id } && status in setOf("pass","fail","skipped"))
        val obj=if(checksFile.exists()) read(checksFile) else JSONObject()
        obj.put(id,status)
        write(checksFile,obj)
        revision.value++
    }
    fun event(name: String, detail: String, sample: JSONObject? = null) = synchronized(lock) {
        val obj=if(eventsFile.exists()) read(eventsFile) else JSONObject().put("events",JSONArray()).put("dropped",0)
        val array=obj.getJSONArray("events")
        if (array.length() >= 1000) obj.put("dropped",obj.optInt("dropped")+1)
        else array.put(JSONObject().put("event",name).put("detail",detail)
            .put("elapsed_realtime_ms",SystemClock.elapsedRealtime()).put("epoch_ms",System.currentTimeMillis())
            .put("sample",sample ?: JSONObject.NULL))
        write(eventsFile,obj)
    }
    private fun thermal() = app.getSystemService(PowerManager::class.java)?.currentThermalStatus ?: -1
    fun metrics(): JSONObject {
        val m=ActivityManager.MemoryInfo()
        app.getSystemService(ActivityManager::class.java)?.getMemoryInfo(m)
        val d=Debug.MemoryInfo()
        Debug.getMemoryInfo(d)
        val runtime=Runtime.getRuntime()
        return JSONObject().put("java_heap_used_bytes",runtime.totalMemory()-runtime.freeMemory())
            .put("java_heap_max_bytes",runtime.maxMemory()).put("native_heap_allocated_bytes",Debug.getNativeHeapAllocatedSize())
            .put("pss_kib",d.totalPss).put("native_pss_kib",d.nativePss).put("dalvik_pss_kib",d.dalvikPss)
            .put("system_available_bytes",m.availMem).put("system_low_memory",m.lowMemory)
            .put("thermal_status",thermal()).put("free_storage_bytes",root.usableSpace)
    }

    /** Export only this run; streamed ZIP and SHA-256, never load photos into heap. */
    fun export(): File = synchronized(lock) {
        val r=rows()
        val p=progress()
        val completedSteps=saved(r)
        val files=r.mapNotNull(::linked)
        val unlinked = unlinkedPhotos(r)
        val bytes=(files+unlinked).sumOf { it.length() }
        val share=File(app.cacheDir,"guided-share")
        check(share.isDirectory || share.mkdirs())
        check(share.usableSpace > bytes + RESERVE) { "guided_export_storage" }
        val zip=File(share,"LensNext_Validation_v"+versionCode+"_"+System.currentTimeMillis()+".zip")
        val tmp=File(share,zip.name+".tmp")
        val checks=checkValues()
        val timings=r.filter(::valid).mapNotNull { it.optDouble("elapsed_ms").takeIf { v -> v.isFinite() && v >= 0 } }
        val summary=JSONObject().put("schema","lens-next-guided-validation-v1").put("session",meta)
            .put("export_version_code",versionCode).put("export_version_name",versionName)
            .put("device",JSONObject().put("manufacturer",Build.MANUFACTURER).put("model",Build.MODEL)
                .put("sdk",Build.VERSION.SDK_INT).put("release",Build.VERSION.RELEASE).put("abis",JSONArray(Build.SUPPORTED_ABIS.toList())))
            .put("captured_scene_steps",p.scenes).put("required_scene_steps",20)
            .put("captured_protocol_steps",p.saved).put("stress_target_total",100)
            .put("attempts",r.size).put("successful_attempts",r.count(::valid))
            .put("failed_or_incomplete_attempts",r.count { !valid(it) })
            .put("unlinked_photo_count",unlinked.size)
            .put("manual_checks",JSONArray(GuidedProtocol.checks.map { JSONObject().put("id",it.id)
                .put("instruction",it.instruction).put("status",checks[it.id] ?: "not_tested").put("evidence","user_reported") }))
            .put("protocol",JSONArray(GuidedProtocol.steps.map { JSONObject().put("id",it.id).put("scene",it.scene)
                .put("orientation",it.orientation ?: JSONObject.NULL).put("stress",it.stress)
                .put("status",if(it.id in completedSteps) "capture_verified" else "not_tested") }))
            .put("elapsed_ms_p50",GuidedProtocol.percentile(timings,0.5) ?: JSONObject.NULL)
            .put("elapsed_ms_p95",GuidedProtocol.percentile(timings,0.95) ?: JSONObject.NULL)
            .put("elapsed_ms_p99",GuidedProtocol.percentile(timings,0.99) ?: JSONObject.NULL)
            .put("export_resources",metrics())
            .put("not_implemented",JSONArray(listOf("raw16_dng","raw_yuv_session_negotiation","oem_extensions","gpu_compute_validation","forced_storage_full","same_shutter_fallback")))
            .put("limitations","JPEG only. Scene labels and manual checks are not objective image-quality evidence. Memory samples exclude unmeasured HAL/GPU allocations; elapsed time is capture effect to save. No private device identifiers requested.")
        val inventory=runCatching { CameraInventory.read(app) }.getOrElse {
            JSONObject().put("status","failed").put("error_type",it.javaClass.simpleName).toString()
        }
        val hashes=mutableListOf<String>()
        try {
            ZipOutputStream(tmp.outputStream().buffered()).use { out ->
                fun entry(name: String, input: java.io.InputStream) {
                    val digest=MessageDigest.getInstance("SHA-256")
                    out.putNextEntry(ZipEntry(name))
                    input.use { source ->
                        val buffer=ByteArray(64*1024)
                        while(true) { val n=source.read(buffer); if(n<0) break; out.write(buffer,0,n); digest.update(buffer,0,n) }
                    }
                    out.closeEntry()
                    hashes.add(digest.digest().joinToString("") { "%02x".format(it) }+"  "+name)
                }
                fun json(name:String, text:String) = entry(name,text.byteInputStream(Charsets.UTF_8))
                json("report.json",summary.toString(2))
                json("camera-inventory.json",inventory)
                json("attempts.json",JSONArray(r).toString(2))
                json("lifecycle.json",if(eventsFile.exists()) read(eventsFile).toString(2) else """{"events":[],"dropped":0}""")
                for (file in files) entry("photos/"+file.name,file.inputStream())
                for (file in unlinked) entry("unlinked-photos/"+file.name,file.inputStream())
                json("README.txt","Lens Next guided physical JPEG validation. Photos are original test captures, not gallery scans. Inspect privacy before sharing. Manual checks are self-reported; unsupported and untested routes are explicit.\n")
                out.putNextEntry(ZipEntry("SHA256SUMS.txt"))
                out.write((hashes.joinToString("\n")+"\n").toByteArray(Charsets.UTF_8))
                out.closeEntry()
            }
            check(tmp.renameTo(zip) && zip.length()>0)
            // Retain the two most recent archives for share targets; original run remains private.
            share.listFiles().orEmpty().filter { it.name.endsWith(".zip") }.sortedByDescending { it.lastModified() }.drop(2).forEach { it.delete() }
            zip
        } finally { tmp.delete() }
    }
    companion object {
        private val lock=Any()
        private val revision=MutableStateFlow(0L)
        private val LEGACY=Regex("v[0-9]+")
        private val ID=Regex("[0-9a-f-]{36}")
        private const val MAX_ATTEMPTS=150
        private const val MAX_BYTES=512L*1024*1024
        private const val RESERVE=64L*1024*1024
        fun open(context: Context): GuidedRun {
            val app=context.applicationContext
            @Suppress("DEPRECATION")
            val info=app.packageManager.getPackageInfo(app.packageName,0)
            val code=info.longVersionCode
            return synchronized(lock) {
                val parent=File(app.filesDir,"guided-validation")
                check(parent.isDirectory || parent.mkdirs())
                val active=File(parent,"active-v1")
                if (!active.exists()) {
                    val previous=parent.listFiles().orEmpty().filter { dir ->
                        dir.isDirectory && LEGACY.matches(dir.name) &&
                            (File(dir,"photos").listFiles().orEmpty().any { it.isFile && it.length()>0 } ||
                             File(dir,"attempts").listFiles().orEmpty().any { it.name.endsWith(".json") } ||
                             File(dir,"checks.json").isFile)
                    }.maxByOrNull { it.name.drop(1).toLongOrNull() ?: 0L }
                    // Same filesystem, atomic directory move. Never delete another run.
                    if (previous != null) check(previous.renameTo(active)) { "guided_migration_failed" }
                }
                GuidedRun(app,active,code,info.versionName ?: "unknown")
            }
        }
    }
}
