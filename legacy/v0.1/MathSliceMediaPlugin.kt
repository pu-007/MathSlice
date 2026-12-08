package app.mathslice.mobile

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Base64
import android.util.Log
import android.widget.Toast
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import com.getcapacitor.JSArray
import com.getcapacitor.JSObject
import com.getcapacitor.PermissionState
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.ActivityCallback
import com.getcapacitor.annotation.CapacitorPlugin
import com.getcapacitor.annotation.Permission
import com.getcapacitor.annotation.PermissionCallback
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.Executors

@CapacitorPlugin(
    name = "MathSliceMedia",
    permissions = [
        Permission(alias = "photos", strings = [Manifest.permission.READ_MEDIA_IMAGES]),
        Permission(alias = "legacyPhotos", strings = [Manifest.permission.READ_EXTERNAL_STORAGE])
    ]
)
class MathSliceMediaPlugin : Plugin() {
    private data class Upload(val file: File, val stream: FileOutputStream, val expected: Long, var written: Long = 0)
    private data class Source(val stream: InputStream, var read: Long = 0)
    private val executor = Executors.newSingleThreadExecutor()
    private val uploads = mutableMapOf<String, Upload>()
    private val sources = mutableMapOf<String, Source>()
    private lateinit var trashLauncher: ActivityResultLauncher<IntentSenderRequest>
    private var trashCall: PluginCall? = null
    private var trashUris: List<Uri> = emptyList()
    private var trashWanted = true
    private val resolver get() = context.contentResolver
    private val journal get() = context.getSharedPreferences("mathslice-pending-media", 0)

    override fun load() {
        trashLauncher = bridge.registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            val call = trashCall ?: return@registerForActivityResult
            trashCall = null
            val confirmed = result.resultCode == Activity.RESULT_OK
            // Query the real flag; an empty read means the provider hides trashed rows, so the confirmation stands.
            val states = if (confirmed) trashUris.map { trashedState(it) } else emptyList()
            val changed = confirmed && states.none { it != null && it != trashWanted }
            val reason = when {
                !confirmed -> "未在系统确认中改变来源，来源照片保留"
                !changed -> "系统未更新来源照片的回收状态"
                else -> ""
            }
            call.resolve(JSObject().put("changed", changed).put("cancelled", !confirmed).put("reason", reason).put("uris", JSArray(trashUris.map { it.toString() })))
        }
        executor.execute {
            for ((token, raw) in journal.all) {
                try {
                    val uri = Uri.parse(raw as String)
                    resolver.query(uri, arrayOf(MediaStore.Images.Media.IS_PENDING), null, null, null)?.use { cursor ->
                        if (cursor.moveToFirst() && cursor.getInt(0) == 1) resolver.delete(uri, null, null)
                    }
                    journal.edit().remove(token).commit()
                } catch (error: Exception) { Log.e("MathSlice", "Pending media cleanup failed", error) }
            }
            context.cacheDir.listFiles()?.filter { it.name.startsWith("mathslice-upload-") }?.forEach {
                if (!it.delete()) Log.w("MathSlice", "Could not remove stale upload ${it.name}")
            }
        }
    }

    private fun task(call: PluginCall, action: () -> JSObject = { JSObject() }) {
        executor.execute {
            try { call.resolve(action()) }
            catch (error: Exception) { Log.e("MathSlice", "Native media operation failed", error); call.reject(error.message ?: "原生图片操作失败", "MEDIA_ERROR", error) }
        }
    }
    private fun token(call: PluginCall): String = requireNotNull(call.getString("token")) { "缺少任务标识" }
    private fun photoAlias(): String = if (Build.VERSION.SDK_INT >= 33) "photos" else "legacyPhotos"

    private fun status(): JSObject {
        val photos = getPermissionState(photoAlias()) == PermissionState.GRANTED
        val manage = MediaStore.canManageMedia(context)
        val reason = when {
            manage -> "已获媒体管理授权，收回来源照片时免逐张确认"
            photos -> "已允许读取照片；收回来源时系统会请求一次确认"
            else -> "尚未允许读取相册；导入仍可单独选择图片，收回来源时由系统确认"
        }
        return JSObject().put("supported", true).put("granted", manage).put("photos", photos).put("manage", manage).put("reason", reason)
    }

    /** One bridge call uploads the original file only when its URI cannot be read natively. */
    @PluginMethod
    fun beginUpload(call: PluginCall) = task(call) {
        require(uploads.isEmpty()) { "上一张原图仍在传输" }
        val expected = call.getLong("size") ?: 0L
        require(expected in 1L..(256L * 1024 * 1024)) { "图片大小无效或超过 256 MiB" }
        require(context.cacheDir.usableSpace > expected * 2 + 1048576) { "手机可用空间不足" }
        val token = UUID.randomUUID().toString()
        val file = File(context.cacheDir, "mathslice-upload-$token.bin")
        uploads[token] = Upload(file, FileOutputStream(file), expected)
        JSObject().put("token", token)
    }

    @PluginMethod
    fun appendUpload(call: PluginCall) = task(call) {
        val upload = requireNotNull(uploads[token(call)]) { "原图传输任务不存在" }
        val encoded = requireNotNull(call.getString("data")) { "缺少图片分块" }
        require(encoded.length <= 262144) { "图片分块超过上限" }
        require(call.getLong("offset") == upload.written) { "图片分块顺序错误" }
        val bytes = Base64.decode(encoded, Base64.NO_WRAP)
        require(upload.written + bytes.size <= upload.expected) { "图片字节数超出预期" }
        upload.stream.write(bytes)
        upload.written += bytes.size
        JSObject()
    }

    @PluginMethod
    fun closeUpload(call: PluginCall) = task(call) {
        uploads.remove(token(call))?.let {
            try { it.stream.close() } finally { if (!it.file.delete()) Log.w("MathSlice", "Could not remove upload ${it.file.name}") }
        }
        JSObject()
    }

    /** Decodes one source image and writes every requested region straight into the gallery. */
    @PluginMethod
    fun exportPage(call: PluginCall) = task(call) {
        val width = requireNotNull(call.getInt("width")) { "缺少图片宽度" }
        val height = requireNotNull(call.getInt("height")) { "缺少图片高度" }
        require(width in 1..32767 && height in 1..32767) { "图片尺寸无效" }
        val items = requireNotNull(call.getArray("items")) { "缺少导出区域" }
        require(items.length() in 1..64) { "导出区域数量无效" }
        val token = call.getString("token")
        val uri = call.getString("uri")?.let { Uri.parse(it) }
        val source = try { decodeSource(token, uri) } catch (error: Exception) {
            throw IllegalArgumentException("SOURCE_UNREADABLE:${error.message ?: "无法读取来源图片"}")
        }
        try {
            val output = JSArray()
            for (index in 0 until items.length()) {
                val item = items.getJSONObject(index)
                val name = (item.getString("name") ?: "MathSlice.png").take(120)
                val entry = JSObject().put("key", item.getString("key")).put("name", name)
                try {
                    val left = item.getInt("x")
                    val top = item.getInt("y")
                    val right = left + item.getInt("width")
                    val bottom = top + item.getInt("height")
                    entry.put("uri", saveRegion(source, left, top, right, bottom, name).toString())
                } catch (error: Exception) {
                    Log.e("MathSlice", "Region save failed", error)
                    entry.put("error", error.message ?: "保存失败")
                }
                output.put(entry)
            }
            JSObject().put("items", output)
        } finally { source.recycle() }
    }

    private fun decodeSource(token: String?, uri: Uri?): Bitmap {
        val source = when {
            token != null -> ImageDecoder.createSource(sourceFile(token))
            uri != null -> {
                require(uri.scheme == "content") { "来源图片地址不合法" }
                ImageDecoder.createSource(resolver, uri)
            }
            else -> throw IllegalArgumentException("缺少来源图片")
        }
        return ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
            // Software + mutable keeps createBitmap copying subregions and allows reuse across items.
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = true
        }
    }

    private fun sourceFile(token: String): File {
        val upload = requireNotNull(uploads[token]) { "原图传输任务不存在" }
        upload.stream.flush()
        upload.stream.close()
        require(upload.written == upload.expected) { "原图传输不完整" }
        return upload.file
    }

    private fun saveRegion(source: Bitmap, left: Int, top: Int, right: Int, bottom: Int, name: String): Uri {
        require(left >= 0 && top >= 0 && right <= source.width && bottom <= source.height && right > left && bottom > top) { "裁切区域超出图片范围" }
        val region = Bitmap.createBitmap(source, left, top, right - left, bottom - top)
        try {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/MathSlice")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)) { "无法创建相册图片" }
            val key = UUID.randomUUID().toString()
            try {
                require(journal.edit().putString(key, uri.toString()).commit()) { "无法记录保存任务" }
                val stream = requireNotNull(resolver.openOutputStream(uri, "w")) { "无法写入相册" }
                BufferedOutputStream(stream, 64 * 1024).use { output ->
                    require(region.compress(Bitmap.CompressFormat.PNG, 100, output)) { "PNG 编码失败" }
                }
                require(resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null) == 1) { "图片写入完成但发布到相册失败" }
                journal.edit().remove(key).commit()
                return uri
            } catch (error: Exception) {
                try { resolver.delete(uri, null, null); journal.edit().remove(key).commit() }
                catch (cleanup: Exception) { Log.e("MathSlice", "Incomplete media cleanup deferred", cleanup) }
                throw error
            }
        } finally { if (region !== source) region.recycle() }
    }

    @PluginMethod
    fun pickImages(call: PluginCall) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            type = "image/*"; addCategory(Intent.CATEGORY_OPENABLE)
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(call, intent, "imagesPicked")
    }

    @ActivityCallback
    private fun imagesPicked(call: PluginCall?, result: ActivityResult) {
        if (call == null) return
        if (result.resultCode != Activity.RESULT_OK) { call.resolve(JSObject().put("images", JSArray())); return }
        task(call) {
            val intent = requireNotNull(result.data)
            val uris = mutableListOf<Uri>()
            intent.clipData?.let { clip -> for (index in 0 until clip.itemCount) uris.add(clip.getItemAt(index).uri) }
            if (uris.isEmpty()) intent.data?.let { uris.add(it) }
            val images = JSArray()
            for (uri in uris.distinct()) {
                try { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                catch (error: SecurityException) { Log.w("MathSlice", "Provider does not offer persistent URI access", error) }
                var name = "作业图片"
                var size = -1L
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) { name = cursor.getString(0) ?: name; if (!cursor.isNull(1)) size = cursor.getLong(1) }
                }
                val mediaUri = try { if (uri.authority == MediaStore.AUTHORITY) uri else MediaStore.getMediaUri(context, uri) }
                    catch (error: Exception) { Log.w("MathSlice", "Provider cannot map source to MediaStore", error); null }
                images.put(JSObject().put("uri", uri.toString()).put("mediaUri", mediaUri?.toString() ?: org.json.JSONObject.NULL).put("name", name).put("mime", resolver.getType(uri) ?: "image/jpeg").put("size", size))
            }
            JSObject().put("images", images)
        }
    }

    @PluginMethod
    fun openSource(call: PluginCall) = task(call) {
        require(sources.isEmpty()) { "上一张图片尚未读取完成" }
        val uri = Uri.parse(requireNotNull(call.getString("uri")))
        require(uri.scheme == "content") { "来源图片地址不合法" }
        val stream = requireNotNull(resolver.openInputStream(uri)) { "无法读取来源图片" }
        val token = UUID.randomUUID().toString(); sources[token] = Source(stream)
        JSObject().put("token", token)
    }

    @PluginMethod
    fun readSource(call: PluginCall) = task(call) {
        val source = requireNotNull(sources[token(call)]) { "来源读取任务不存在" }
        val buffer = ByteArray(192 * 1024)
        val count = source.stream.read(buffer)
        source.read += maxOf(0, count)
        require(source.read <= 80L * 1024 * 1024) { "来源图片超过 80 MiB" }
        JSObject().put("data", if (count > 0) Base64.encodeToString(buffer, 0, count, Base64.NO_WRAP) else "").put("done", count < 0)
    }

    @PluginMethod
    fun closeSource(call: PluginCall) = task(call) { sources.remove(token(call))?.stream?.close(); JSObject() }

    @PluginMethod
    fun manageStatus(call: PluginCall) { call.resolve(status()) }

    @PluginMethod
    fun requestManage(call: PluginCall) {
        if (getPermissionState(photoAlias()) != PermissionState.GRANTED) requestPermissionForAlias(photoAlias(), call, "photosPermissionReturned")
        else openManage(call)
    }

    @PermissionCallback
    private fun photosPermissionReturned(call: PluginCall) {
        if (getPermissionState(photoAlias()) == PermissionState.GRANTED) openManage(call) else call.resolve(status())
    }

    private fun openManage(call: PluginCall) {
        if (MediaStore.canManageMedia(context)) { call.resolve(status()); return }
        try { startActivityForResult(call, Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA, Uri.parse("package:${context.packageName}")), "managePermissionReturned") }
        catch (error: Exception) { call.reject("系统未提供媒体管理授权入口", "PERMISSION_UNAVAILABLE", error) }
    }

    @ActivityCallback
    private fun managePermissionReturned(call: PluginCall?, result: ActivityResult) { call?.resolve(status()) }

    @PluginMethod
    fun trashSources(call: PluginCall) {
        val wanted = call.getBoolean("trashed") ?: true
        val allowPrompt = call.getBoolean("allowPrompt") == true
        if (!allowPrompt && !MediaStore.canManageMedia(context)) {
            call.resolve(JSObject().put("changed", false).put("reason", "未获媒体管理授权，来源照片保留，使用应用回收站"))
            return
        }
        if (trashCall != null) { call.reject("已有来源回收任务正在执行"); return }
        val values = call.getArray("uris") ?: run { call.reject("缺少来源图片地址"); return }
        val uris = (0 until values.length()).mapNotNull { index -> mediaUri(values.getString(index)) }.distinct()
        if (uris.isEmpty()) { call.resolve(JSObject().put("changed", false).put("reason", "来源无法映射到系统相册，应用副本仍可恢复")); return }
        if (uris.size > 1000) { call.reject("一次回收来源数量过多"); return }
        try {
            val request = MediaStore.createTrashRequest(resolver, uris, wanted)
            trashCall = call; trashUris = uris; trashWanted = wanted
            activity.runOnUiThread { trashLauncher.launch(IntentSenderRequest.Builder(request.intentSender).build()) }
        } catch (error: Exception) {
            trashCall = null
            call.resolve(JSObject().put("changed", false).put("reason", "系统未允许收回来源：${error.message}"))
        }
    }

    private fun mediaUri(raw: String?): Uri? {
        val uri = raw?.let { Uri.parse(it) } ?: return null
        if (uri.scheme != "content") return null
        if (uri.authority == MediaStore.AUTHORITY) return uri
        return try { MediaStore.getMediaUri(context, uri) } catch (error: Exception) {
            Log.w("MathSlice", "Provider cannot map source to MediaStore", error); null
        }
    }

    private fun trashedState(uri: Uri): Boolean? = try {
        resolver.query(uri, arrayOf(MediaStore.Images.Media.IS_TRASHED), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getInt(0) == 1 else null
        }
    } catch (error: Exception) { Log.w("MathSlice", "Cannot read trash state", error); null }

    @PluginMethod
    fun notify(call: PluginCall) {
        val text = (call.getString("text") ?: "已保存").take(100)
        activity.runOnUiThread { Toast.makeText(context, text, Toast.LENGTH_SHORT).show() }
        call.resolve()
    }

    override fun handleOnDestroy() {
        executor.execute {
            uploads.values.forEach { upload -> try { upload.stream.close(); upload.file.delete() } catch (error: Exception) { Log.e("MathSlice", "Export shutdown cleanup failed", error) } }
            sources.values.forEach { source -> try { source.stream.close() } catch (error: Exception) { Log.e("MathSlice", "Source shutdown cleanup failed", error) } }
            uploads.clear(); sources.clear()
        }
        executor.shutdown()
    }
}
