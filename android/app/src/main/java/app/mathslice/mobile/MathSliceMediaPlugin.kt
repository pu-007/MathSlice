package app.mathslice.mobile

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.Intent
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
import java.io.File
import java.io.FileInputStream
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
    private data class Output(val file: File, val stream: FileOutputStream, val name: String, val expected: Int, var written: Int = 0)
    private data class Source(val stream: InputStream, var read: Long = 0)
    private val executor = Executors.newSingleThreadExecutor()
    private val outputs = mutableMapOf<String, Output>()
    private val sources = mutableMapOf<String, Source>()
    private lateinit var trashLauncher: ActivityResultLauncher<IntentSenderRequest>
    private var trashCall: PluginCall? = null
    private val resolver get() = context.contentResolver
    private val journal get() = context.getSharedPreferences("mathslice-pending-media", 0)

    override fun load() {
        trashLauncher = bridge.registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            trashCall?.resolve(JSObject().put("changed", result.resultCode == Activity.RESULT_OK).put("reason", if (result.resultCode == Activity.RESULT_OK) "" else "系统未完成来源图片回收"))
            trashCall = null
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
            context.cacheDir.listFiles()?.filter { it.name.startsWith("mathslice-export-") }?.forEach {
                if (!it.delete()) Log.w("MathSlice", "Could not remove stale export ${it.name}")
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
        val granted = MediaStore.canManageMedia(context) && getPermissionState(photoAlias()) == PermissionState.GRANTED
        return JSObject().put("supported", true).put("granted", granted).put("reason", if (granted) "已授权免逐张确认" else "未授权媒体管理，来源图片将保留")
    }

    @PluginMethod
    fun begin(call: PluginCall) = task(call) {
        require(outputs.isEmpty()) { "已有图片正在保存" }
        val expected = call.getInt("size") ?: 0
        require(expected in 1..268435456) { "图片大小无效或超过 256 MiB" }
        val base = (call.getString("name") ?: "MathSlice.png").substringBeforeLast('.').replace(Regex("[<>:\"/\\\\|?*\\p{Cntrl}]"), "_").take(55)
        val name = "${base}_${UUID.randomUUID().toString().take(8)}.png"
        val token = UUID.randomUUID().toString()
        val file = File(context.cacheDir, "mathslice-export-$token.png")
        require(context.cacheDir.usableSpace > expected.toLong() * 2 + 1048576) { "手机可用空间不足" }
        outputs[token] = Output(file, FileOutputStream(file), name, expected)
        JSObject().put("token", token)
    }

    @PluginMethod
    fun append(call: PluginCall) = task(call) {
        val output = requireNotNull(outputs[token(call)]) { "保存任务不存在" }
        val encoded = requireNotNull(call.getString("data")) { "缺少图片分块" }
        require(encoded.length <= 262144) { "图片分块超过上限" }
        require(call.getInt("offset") == output.written) { "图片分块顺序错误" }
        val bytes = Base64.decode(encoded, Base64.NO_WRAP)
        require(output.written + bytes.size <= output.expected) { "图片字节数超出预期" }
        output.stream.write(bytes)
        output.written += bytes.size
        JSObject()
    }

    @PluginMethod
    fun finish(call: PluginCall) = task(call) {
        val token = token(call)
        val output = requireNotNull(outputs.remove(token)) { "保存任务不存在" }
        var uri: Uri? = null
        try {
            output.stream.flush(); output.stream.fd.sync(); output.stream.close()
            require(output.written == output.expected) { "图片传输不完整" }
            val header = ByteArray(8)
            FileInputStream(output.file).use { require(it.read(header) == 8) { "PNG 数据不完整" } }
            require(header.contentEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))) { "输出不是有效的 PNG" }
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, output.name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/MathSlice")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            uri = requireNotNull(resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)) { "无法创建相册图片" }
            require(journal.edit().putString(token, uri.toString()).commit()) { "无法记录保存任务" }
            resolver.openOutputStream(uri, "w").use { destination ->
                requireNotNull(destination) { "无法写入相册" }
                FileInputStream(output.file).use { source -> source.copyTo(destination, 65536) }
                destination.flush()
            }
            val publish = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            require(resolver.update(uri, publish, null, null) == 1) { "图片写入完成但发布到相册失败" }
            journal.edit().remove(token).commit()
            JSObject().put("name", output.name).put("uri", uri.toString())
        } catch (error: Exception) {
            uri?.let { pending ->
                try { resolver.delete(pending, null, null); journal.edit().remove(token).commit() }
                catch (cleanup: Exception) { Log.e("MathSlice", "Incomplete media cleanup deferred", cleanup) }
            }
            throw error
        } finally {
            output.stream.close()
            if (!output.file.delete()) Log.w("MathSlice", "Could not remove export cache")
        }
    }

    @PluginMethod
    fun abort(call: PluginCall) = task(call) {
        outputs.remove(token(call))?.let { it.stream.close(); if (!it.file.delete()) Log.w("MathSlice", "Could not remove aborted export") }
        JSObject()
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
        if (!status().getBoolean("granted")) { call.resolve(JSObject().put("changed", false).put("reason", "未获媒体管理授权，来源文件保留，使用应用回收站")); return }
        if (trashCall != null) { call.reject("已有系统回收任务正在执行"); return }
        try {
            val values = requireNotNull(call.getArray("uris"))
            val uris = (0 until values.length()).map { Uri.parse(values.getString(it)) }.distinct()
            require(uris.isNotEmpty() && uris.size <= 1000 && uris.all { it.scheme == "content" && it.authority == MediaStore.AUTHORITY }) { "系统回收来源不合法" }
            val request = MediaStore.createTrashRequest(resolver, uris, call.getBoolean("trashed", true) ?: true)
            trashCall = call
            activity.runOnUiThread { trashLauncher.launch(IntentSenderRequest.Builder(request.intentSender).build()) }
        } catch (error: Exception) { trashCall = null; call.resolve(JSObject().put("changed", false).put("reason", "系统回收不可用，来源已保留：${error.message}")) }
    }

    @PluginMethod
    fun notify(call: PluginCall) {
        val text = (call.getString("text") ?: "已保存").take(100)
        activity.runOnUiThread { Toast.makeText(context, text, Toast.LENGTH_SHORT).show() }
        call.resolve()
    }

    override fun handleOnDestroy() {
        executor.execute {
            outputs.values.forEach { output -> try { output.stream.close(); output.file.delete() } catch (error: Exception) { Log.e("MathSlice", "Export shutdown cleanup failed", error) } }
            sources.values.forEach { source -> try { source.stream.close() } catch (error: Exception) { Log.e("MathSlice", "Source shutdown cleanup failed", error) } }
            outputs.clear(); sources.clear()
        }
        executor.shutdown()
    }
}
