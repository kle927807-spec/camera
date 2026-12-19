package org.labtimer.camera

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.*
import android.media.MediaScannerConnection
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.*
import android.provider.MediaStore
import android.view.*
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToLong

class MainActivity : ComponentActivity() {
    private lateinit var preview: PreviewView
    private lateinit var status: TextView
    private lateinit var points: EditText
    private lateinit var experiment: EditText
    private lateinit var watermark: CheckBox
    private lateinit var sound: CheckBox
    private lateinit var root: LinearLayout
    private lateinit var shade: FrameLayout
    private var capture: ImageCapture? = null
    private var provider: ProcessCameraProvider? = null
    private var front = false
    private val main = Handler(Looper.getMainLooper())
    private val io get() = worker
    companion object { private val worker = Executors.newSingleThreadExecutor() }
    private val jobs = ArrayDeque<Shot>()
    private val records = mutableListOf<List<String>>()
    private var busy = false
    private var generation = 0
    private var running = false
    private var started = false
    private var base = 0L
    private var accumulated = 0L
    private var schedule = emptyList<Long>()
    private var next = 0
    private val warned = mutableSetOf<Int>()
    private var tone: ToneGenerator? = null
    private data class Shot(val planned: Long?, val elapsed: Long, val date: Long,
        val id: String, val mark: Boolean, val generation: Int)
    private fun elapsed() = accumulated + if (running) SystemClock.elapsedRealtime() - base else 0L
    private fun stamp(t: Long, pattern: String) = SimpleDateFormat(pattern, Locale.US).format(Date(t))
    private fun fmt(ms: Long) = String.format(Locale.US, "%.3f", ms / 1000.0)
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun button(parent: LinearLayout, label: String, action: () -> Unit) {
        parent.addView(Button(this).apply { text = label; setOnClickListener { action() } })
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        restoreRecords()
        root = column()
        val scroll = ScrollView(this)
        scroll.addView(root)
        val frame = FrameLayout(this)
        frame.addView(scroll)
        shade = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
            isClickable = true
        }
        shade.addView(Button(this).apply {
            text = "退出黑屏"
            setOnClickListener { black(false) }
        }, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        frame.addView(shade)
        setContentView(frame)
        preview = PreviewView(this)
        root.addView(preview, LinearLayout.LayoutParams(-1, dp(260)))
        status = TextView(this).apply { text = "等待开始"; textSize = 18f; setPadding(dp(12), dp(8), dp(12), dp(8)) }
        root.addView(status)
        experiment = EditText(this).apply { hint = "实验编号"; setText("实验001"); isSingleLine = true }
        root.addView(experiment)
        points = EditText(this).apply {
            hint = "时间节点（分钟或带 s 的秒）"
            setText("0, 3.5, 10.5, 14")
        }
        root.addView(points)
        button(root, "添加节点") {
            val input = EditText(this).apply { hint = "例如 3.5 或 5s" }
            android.app.AlertDialog.Builder(this).setTitle("添加时间节点").setView(input)
                .setPositiveButton("添加") { _, _ ->
                    if (!started) points.setText(points.text.toString().trimEnd(',', ' ') + ", " + input.text.toString())
                    else toast("请先重置")
                }.setNegativeButton("取消", null).show()
        }
        button(root, "快速验证 5s / 10s / 15s") { preset("5s, 10s, 15s") }
        button(root, "加入基准照") {
            if (!started) points.setText("0, " + points.text.toString()) else toast("请先重置")
        }
        watermark = CheckBox(this).apply { text = "照片底部添加数据水印"; isChecked = true }
        sound = CheckBox(this).apply { text = "提前 20 秒声音提醒"; isChecked = false }
        root.addView(watermark); root.addView(sound)
        button(root, "切换前后摄像头") {
            if (busy) toast("正在保存，请稍后切换") else { front = !front; bindCamera() }
        }
        button(root, "开始 / 继续") { startTimer() }
        button(root, "暂停") { pauseTimer() }
        button(root, "重置计时") { resetTimer() }
        button(root, "手动补拍") { enqueue(null) }
        button(root, "省电黑屏") { black(true) }
        button(root, "导出 CSV 日志") { exportCsv() }
        requestCamera()
    }
    private fun requestCamera() {
        val perms = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT <= 28) perms.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        val missing = perms.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) bindCamera() else requestPermissions(missing.toTypedArray(), 10)
    }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 10) {
            if (permissions.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }) bindCamera()
            else toast("请在系统设置中授予相机和所需存储权限")
        }
    }
    private fun bindCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val p = future.get()
                val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                if (!p.hasCamera(selector)) { front = !front; toast("该摄像头不可用"); return@addListener }
                p.unbindAll()
                val view = Preview.Builder().build()
                view.setSurfaceProvider(preview.surfaceProvider)
                val photo = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setJpegQuality(100).build()
                p.bindToLifecycle(this, selector, view, photo)
                provider = p
                capture = photo
            } catch (e: Exception) { toast("相机启动失败：${e.message}") }
        }, ContextCompat.getMainExecutor(this))
    }
    private fun preset(value: String) {
        if (started) toast("请先重置") else points.setText(value)
    }
    private fun parse(): List<Long> {
        val tokens = points.text.toString().split(Regex("[,，\\s]+")).filter { it.isNotBlank() }
        require(tokens.isNotEmpty()) { "请输入节点" }
        return tokens.map {
            val seconds = it.endsWith("s", true)
            val v = (if (seconds) it.dropLast(1) else it).toDouble()
            val ms = v * if (seconds) 1000 else 60000
            require(ms.isFinite() && ms >= 0 && ms <= 31536000000.0) { "节点超出范围" }
            ms.roundToLong()
        }.distinct().sorted()
    }
    private fun startTimer() {
        if (running) return
        if (capture == null) { toast("相机尚未就绪"); return }
        if (!started) {
            try { schedule = parse() } catch (e: Exception) { toast("节点格式错误：${e.message}"); return }
            started = true
            points.isEnabled = false
            experiment.isEnabled = false
        }
        base = SystemClock.elapsedRealtime()
        running = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        main.removeCallbacks(tick)
        main.post(tick)
    }
    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            val t = elapsed()
            while (next < schedule.size && schedule[next] <= t) {
                enqueue(schedule[next]); next++
            }
            if (sound.isChecked) {
                for (i in next until schedule.size) {
                    val remaining = schedule[i] - t
                    if (remaining in 1..20000 && schedule[i] >= 20000 && warned.add(i)) {
                        try {
                            if (tone == null) tone = ToneGenerator(AudioManager.STREAM_MUSIC, 70)
                            tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 350)
                        } catch (_: Exception) { }
                    }
                }
            }
            status.text = "运行 T+${fmt(t)} 秒  |  节点 $next/${schedule.size}"
            if (next == schedule.size) {
                pauseTimer()
                status.text = "节点已完成  |  T+${fmt(elapsed())} 秒"
                black(false)
                return
            }
            val delay = (schedule[next] - elapsed()).coerceIn(1, 100)
            main.postDelayed(this, delay)
        }
    }
    private fun pauseTimer() {
        if (running) { accumulated = elapsed(); running = false }
        main.removeCallbacks(tick)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (started) status.text = "已暂停  |  T+${fmt(accumulated)} 秒"
    }
    private fun resetTimer() {
        if (busy || jobs.isNotEmpty()) { toast("请等待照片保存完成"); return }
        pauseTimer()
        generation++
        started = false; accumulated = 0; next = 0
        schedule = emptyList(); warned.clear()
        points.isEnabled = true; experiment.isEnabled = true
        status.text = "等待开始"
        black(false)
    }
    private fun black(on: Boolean) {
        shade.visibility = if (on) View.VISIBLE else View.GONE
        val a = window.attributes
        a.screenBrightness = if (on) 0.01f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = a
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else if (!running) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
    private fun enqueue(planned: Long?) {
        if (capture == null) { toast("相机尚未就绪"); return }
        jobs.addLast(Shot(planned, elapsed(), System.currentTimeMillis(), experiment.text.toString(), watermark.isChecked, generation))
        processNext()
    }
    private fun processNext() {
        if (busy || jobs.isEmpty()) return
        val photo = capture ?: return
        val queued = jobs.removeFirst()
        val shot = queued.copy(elapsed = elapsed(), date = System.currentTimeMillis())
        busy = true
        val temp = File.createTempFile("lab_", ".jpg", cacheDir)
        photo.targetRotation = preview.display?.rotation ?: Surface.ROTATION_0
        photo.takePicture(ImageCapture.OutputFileOptions.Builder(temp).build(), ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                    io.execute {
                        val name = "LAB_${stamp(shot.date, "yyyyMMdd_HHmmss_SSS")}.jpg"
                        val ok = try {
                            savePhoto(temp, name, shot); true
                        } catch (_: Exception) { false } catch (_: OutOfMemoryError) { false }
                        temp.delete()
                        main.post {
                            record(listOf(shot.id, shot.planned?.let { fmt(it) } ?: "manual",
                                fmt(shot.elapsed), stamp(shot.date, "yyyy-MM-dd HH:mm:ss.SSS"), if (ok) name else "SAVE_FAILED"))
                            busy = false
                            if (!ok) toast("照片保存失败")
                            processNext()
                        }
                    }
                }
                override fun onError(exception: ImageCaptureException) {
                    temp.delete()
                    record(listOf(shot.id, shot.planned?.let { fmt(it) } ?: "manual", fmt(shot.elapsed),
                        stamp(shot.date, "yyyy-MM-dd HH:mm:ss.SSS"), "CAPTURE_FAILED"))
                    busy = false; toast("拍摄失败"); processNext()
                }
            })
    }
    private fun savePhoto(file: File, name: String, shot: Shot) {
        val exif = ExifInterface(file)
        val orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        val rotation = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSPOSE -> 90f
            ExifInterface.ORIENTATION_ROTATE_180, ExifInterface.ORIENTATION_FLIP_VERTICAL -> 180f
            ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSVERSE -> 270f
            else -> 0f
        }
        val flip = orientation == ExifInterface.ORIENTATION_FLIP_HORIZONTAL ||
            orientation == ExifInterface.ORIENTATION_TRANSPOSE || orientation == ExifInterface.ORIENTATION_TRANSVERSE
        var bitmap: Bitmap? = null
        if (shot.mark || rotation != 0f || flip) {
            val original = BitmapFactory.decodeFile(file.absolutePath) ?: error("JPEG decode")
            val matrix = Matrix().apply { postRotate(rotation); if (flip) postScale(-1f, 1f) }
            val oriented = Bitmap.createBitmap(original, 0, 0, original.width, original.height, matrix, true)
            if (oriented !== original) original.recycle()
            bitmap = oriented.copy(Bitmap.Config.ARGB_8888, true)
            if (bitmap !== oriented) oriented.recycle()
            if (shot.mark) {
                val canvas = Canvas(bitmap!!)
                val size = (bitmap!!.width / 38f).coerceAtLeast(20f)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size; color = Color.WHITE; typeface = Typeface.MONOSPACE }
                val lines = listOf("${shot.id}  T+ ${fmt(shot.elapsed)}s",
                    "Plan: ${shot.planned?.let { fmt(it) + "s" } ?: "manual"}",
                    stamp(shot.date, "yyyy-MM-dd HH:mm:ss.SSS"))
                val pad = size * .4f
                val height = size * 3.8f
                canvas.drawRect(0f, bitmap!!.height - height, bitmap!!.width.toFloat(), bitmap!!.height.toFloat(),
                    Paint().apply { color = 0xAA000000.toInt() })
                lines.forEachIndexed { i, line ->
                    paint.textSize = size
                    if (paint.measureText(line) > bitmap!!.width - 2 * pad)
                        paint.textSize = size * (bitmap!!.width - 2 * pad) / paint.measureText(line)
                    canvas.drawText(line, pad, bitmap!!.height - height + size * (1.15f + i * 1.15f), paint)
                }
            }
        }
        try {
            writeMedia(name, "image/jpeg", true) { out ->
                if (bitmap != null) check(bitmap!!.compress(Bitmap.CompressFormat.JPEG, 100, out))
                else file.inputStream().use { it.copyTo(out) }
            }
        } finally { bitmap?.recycle() }
    }
    private fun writeMedia(name: String, mime: String, image: Boolean, write: (java.io.OutputStream) -> Unit) {
        if (Build.VERSION.SDK_INT >= 29) {
            val resolver = contentResolver
            val collection = if (image) MediaStore.Images.Media.EXTERNAL_CONTENT_URI else MediaStore.Downloads.EXTERNAL_CONTENT_URI
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, if (image) "Pictures/LabTimerCamera" else "Download/LabTimerCamera")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(collection, values) ?: error("MediaStore insert")
            try {
                resolver.openOutputStream(uri)?.use(write) ?: error("MediaStore open")
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) { resolver.delete(uri, null, null); throw e }
        } else {
            val dir = File(Environment.getExternalStoragePublicDirectory(
                if (image) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_DOWNLOADS), "LabTimerCamera")
            check(dir.mkdirs() || dir.isDirectory)
            val file = File(dir, name)
            file.outputStream().use(write)
            MediaScannerConnection.scanFile(this, arrayOf(file.absolutePath), arrayOf(mime), null)
        }
    }
    private fun record(row: List<String>) {
        records.add(row)
        val array = org.json.JSONArray()
        records.forEach { r -> array.put(org.json.JSONArray(r)) }
        getSharedPreferences("lab_records", MODE_PRIVATE).edit().putString("rows", array.toString()).apply()
    }
    private fun restoreRecords() {
        try {
            val array = org.json.JSONArray(getSharedPreferences("lab_records", MODE_PRIVATE).getString("rows", "[]"))
            for (i in 0 until array.length()) {
                val row = array.getJSONArray(i)
                records.add((0 until row.length()).map { row.getString(it) })
            }
        } catch (_: Exception) { }
    }
    private fun exportCsv() {
        if (records.isEmpty()) { toast("暂无记录"); return }
        fun quote(s: String): String {
            val safe = if (s.isNotEmpty() && s[0] in "=+-@\t\r") "'$s" else s
            return "\"" + safe.replace("\"", "\"\"") + "\""
        }
        val csv = "\uFEFF" + (listOf(listOf("实验编号", "计划秒", "实际耗时秒", "日期时间", "文件名")) + records.toList())
            .joinToString("\r\n") { row -> row.joinToString(",") { quote(it) } }
        try {
            writeMedia("LAB_log_${stamp(System.currentTimeMillis(), "yyyyMMdd_HHmmss")}.csv", "text/csv", false) {
                it.write(csv.toByteArray(Charsets.UTF_8))
            }
            toast("已导出到 Download/LabTimerCamera")
        } catch (e: Exception) { toast("导出失败：${e.message}") }
    }
    override fun onStop() {
        if (running) pauseTimer()
        super.onStop()
    }
    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        tone?.release()
        // Pending camera callbacks may still arrive while the activity is being destroyed.
        super.onDestroy()
    }
}
