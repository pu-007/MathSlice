package app.mathslice.mobile

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import app.mathslice.mobile.core.model.Page
import app.mathslice.mobile.feature.EditorViewModel
import app.mathslice.mobile.ui.EditorHost
import app.mathslice.mobile.ui.MathSliceApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Hosts the Compose editor and owns everything that needs a system surface: document pickers,
 * the media-management consent flow, and MediaStore trash requests.
 */
class MainActivity : ComponentActivity() {
    private lateinit var model: EditorViewModel
    private var trashPending: Pair<String, Boolean>? = null
    private var pendingShare: List<Uri>? = null
    private var pendingTrashAfterManage: Pair<String, Boolean>? = null

    private val images = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) importDocuments(uris)
    }
    private val backup = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { it?.let(model::backup) }
    private val restore = registerForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(model::restoreBackup) }
    private val manage = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val deferred = pendingTrashAfterManage
        pendingTrashAfterManage = null
        if (!MediaStore.canManageMedia(this)) {
            model.tell("未获媒体管理授权，系统来源照片保留，应用回收站仍可恢复")
            return@registerForActivityResult
        }
        if (deferred != null) {
            val page = model.state.value.snapshot.pages.firstOrNull { it.id == deferred.first }
            if (page != null && page.mediaUri != null) launchTrash(page, Uri.parse(page.mediaUri), deferred.second)
            else model.tell("来源照片已不在队列，系统相册未改动")
        } else {
            model.tell("已允许媒体管理")
        }
    }
    private val photos = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted.values.any { it }) openManage() else model.tell("未获照片读取授权，仍可通过系统选择器导入图片")
    }
    private val trash = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val pending = trashPending ?: return@registerForActivityResult
        trashPending = null
        lifecycleScope.launch {
            val page = model.state.value.snapshot.pages.firstOrNull { it.id == pending.first }
            val confirmed = result.resultCode == Activity.RESULT_OK
            val actual = withContext(Dispatchers.IO) {
                runCatching {
                    page?.mediaUri?.let { raw ->
                        contentResolver.query(Uri.parse(raw), arrayOf(MediaStore.Images.Media.IS_TRASHED), null, null, null)?.use { cursor ->
                            if (cursor.moveToFirst()) cursor.getInt(0) == 1 else null
                        }
                    }
                }.getOrNull()
            }
            // `actual` is null when the provider does not expose IS_TRASHED. Only claim the system
            // changed the photo when the dialog was confirmed and the provider agrees (or is silent).
            val changed = confirmed && (actual == null || actual == pending.second)
            model.sourceTrashResult(
                pending.first, pending.second, changed,
                if (changed) (if (pending.second) "来源照片已移入系统回收站" else "来源照片已恢复") else "系统未改变来源照片，应用副本仍可恢复"
            )
        }
    }

    /** ACTION_SEND / ACTION_SEND_MULTIPLE / ACTION_VIEW of an image or PDF. */
    private fun sharedUris(intent: Intent?): List<Uri>? {
        val action = intent?.action ?: return null
        if (action !in setOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE, Intent.ACTION_VIEW)) return null
        val uris = when (action) {
            Intent.ACTION_SEND_MULTIPLE -> intent.streamList()
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            else -> listOfNotNull(intent.stream())
        }.filter { it.scheme != null }
        return uris.ifEmpty { null }
    }

    @Suppress("DEPRECATION")
    private fun Intent.stream(): Uri? = getParcelableExtra(Intent.EXTRA_STREAM) as? Uri

    @Suppress("DEPRECATION")
    private fun Intent.streamList(): List<Uri> =
        getParcelableArrayListExtra<android.os.Parcelable>(Intent.EXTRA_STREAM)?.filterIsInstance<Uri>().orEmpty()

    private fun importDocuments(uris: List<Uri>) {
        uris.forEach { uri -> runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
        model.import(uris)
    }

    /** Waits until the ViewModel has finished loading so a cold-start share is not dropped. */
    private fun flushShare() {
        val uris = pendingShare ?: return
        lifecycleScope.launch {
            model.state.first { !it.loading }
            pendingShare = null
            importDocuments(uris)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        sharedUris(intent)?.let { uris -> pendingShare = uris; flushShare() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        pendingShare = sharedUris(intent)
        savedInstanceState?.getString("trashPage")?.let { trashPending = it to savedInstanceState.getBoolean("trashWanted") }
        model = ViewModelProvider(this)[EditorViewModel::class.java]
        model.requestSourceTrash = { page, wanted, allowPrompt -> runOnUiThread { requestTrash(page, wanted, allowPrompt) } }
        setContent {
            MathSliceApp(
                model = model,
                host = EditorHost(
                    importImages = { images.launch(IMPORT_MIME_TYPES) },
                    manageMedia = ::requestManage,
                    exportBackup = { backup.launch("MathSlice-${System.currentTimeMillis()}.mathslice") },
                    restoreBackup = { restore.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) }
                )
            )
        }
        flushShare()
    }

    private fun requestManage() {
        if (MediaStore.canManageMedia(this)) { model.tell("已获媒体管理授权"); return }
        photos.launch(when {
            Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
            Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
            else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        })
    }

    private fun openManage() {
        runCatching { manage.launch(Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA, Uri.parse("package:$packageName"))) }
            .onFailure { model.fail("系统未提供媒体管理入口，仍可导入和导出图片") }
    }

    private fun requestTrash(page: Page, wanted: Boolean, allowPrompt: Boolean) {
        val uri = page.mediaUri?.let(Uri::parse)
        if (uri == null) {
            model.tell("来源照片未关联相册，仅移入应用回收站")
            return
        }
        // Restoring a previously trashed source needs no extra consent; trashing a new one does.
        if (wanted && allowPrompt && !MediaStore.canManageMedia(this) && Build.VERSION.SDK_INT < 36) {
            // Requesting media management is the only way to trash someone else's photo on older
            // releases; Android 16+ shows the system dialog without the special access.
            requestManageThenRetry(page, wanted)
            return
        }
        if (trashPending != null) {
            model.tell("已有系统回收请求，本次来源照片保留")
            return
        }
        launchTrash(page, uri, wanted)
    }

    private fun launchTrash(page: Page, uri: Uri, wanted: Boolean) {
        runCatching {
            val request = MediaStore.createTrashRequest(contentResolver, listOf(uri), wanted)
            trashPending = page.id to wanted
            trash.launch(IntentSenderRequest.Builder(request.intentSender).build())
        }.onFailure {
            trashPending = null
            model.tell(
                if (wanted) "系统无法回收来源照片（${it.message ?: "未授予权限"}），应用副本已保留"
                else "系统来源照片无法恢复（${it.message ?: "未授予权限"}），编辑已恢复"
            )
        }
    }

    /** Stores the pending request and asks for media management once, then retries. */
    private fun requestManageThenRetry(page: Page, wanted: Boolean) {
        pendingTrashAfterManage = page.id to wanted
        if (MediaStore.canManageMedia(this)) {
            pendingTrashAfterManage = null
            launchTrash(page, Uri.parse(page.mediaUri), wanted)
            return
        }
        requestManage()
    }

    private companion object {
        /** Images plus PDF; PDFs are rasterized into pages by the import pipeline. */
        val IMPORT_MIME_TYPES = arrayOf(
            "image/jpeg", "image/png", "image/webp", "image/heic", "image/heif", "application/pdf"
        )
    }

    override fun onSaveInstanceState(outState: Bundle) {
        trashPending?.let { outState.putString("trashPage", it.first); outState.putBoolean("trashWanted", it.second) }
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        if (::model.isInitialized) model.requestSourceTrash = null
        super.onDestroy()
    }
}
