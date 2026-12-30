package app.aerimusic.aeri

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.documentfile.provider.DocumentFile
import com.google.androidgamesdk.GameActivity
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.atomic.AtomicLong

class MainActivity : GameActivity() {
    private lateinit var vault: VaultStore
    private var wakeLock: PowerManager.WakeLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    private val pendingPickerReqId = AtomicLong(0L)
    private var pendingSaveBytes: ByteArray? = null
    private var pendingSaveMime: String = "*/*"
    private val pendingPermReqId = AtomicLong(0L)
    private var notifPermRequested = false

    private val webViewLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val data = result.data
        val reqId = data?.getLongExtra(LoginWebViewActivity.EXTRA_REQ_ID, 0L) ?: 0L
        if (reqId != 0L) {
            val status = data?.getIntExtra(
                LoginWebViewActivity.EXTRA_STATUS,
                LoginWebViewActivity.STATUS_CANCELLED,
            ) ?: LoginWebViewActivity.STATUS_CANCELLED
            val payload = data?.getStringExtra(LoginWebViewActivity.EXTRA_PAYLOAD).orEmpty()
            NativeBridge.nativeOnWebViewResult(reqId, status, payload)
        }
    }

    private val pickFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        val reqId = pendingPickerReqId.getAndSet(0L)
        if (reqId == 0L) return@registerForActivityResult
        if (uri != null) {
            runCatching {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                contentResolver.takePersistableUriPermission(uri, flags)
            }
            prefs().edit().putString(PREF_DOWNLOADS_TREE_URI, uri.toString()).apply()
            NativeBridge.nativeOnFilePickerResult(reqId, uri.toString())
        } else {
            NativeBridge.nativeOnFilePickerResult(reqId, "")
        }
    }

    private val pickSingleFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        val reqId = pendingPickerReqId.getAndSet(0L)
        if (reqId == 0L) return@registerForActivityResult
        val path = uri?.let { copyUriToCache(it) }.orEmpty()
        NativeBridge.nativeOnFilePickerResult(reqId, path)
    }

    private val pickMultipleFilesLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        val reqId = pendingPickerReqId.getAndSet(0L)
        if (reqId == 0L) return@registerForActivityResult
        val paths = uris.mapNotNull { copyUriToCache(it) }
        NativeBridge.nativeOnFilePickerResult(reqId, paths.joinToString("\n"))
    }

    private val saveFileLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val reqId = pendingPickerReqId.getAndSet(0L)
        val bytes = pendingSaveBytes
        pendingSaveBytes = null
        if (reqId == 0L) return@registerForActivityResult
        val uri = if (result.resultCode == Activity.RESULT_OK) result.data?.data else null
        if (uri == null || bytes == null) {
            NativeBridge.nativeOnFilePickerResult(reqId, "")
            return@registerForActivityResult
        }
        val out = runCatching {
            contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                ?: error("could not open output stream")
            uri.toString()
        }.getOrElse { "ERR:${it.message ?: "write failed"}" }
        NativeBridge.nativeOnFilePickerResult(reqId, out)
    }

    private val recordAudioPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val reqId = pendingPermReqId.getAndSet(0L)
        if (reqId != 0L) {
            NativeBridge.nativeOnPermissionResult(reqId, granted)
        }
    }

    private val simplePermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { _ -> }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        activeActivity = java.lang.ref.WeakReference(this)
        AeriLog.i("Activity", "onCreate")
        vault = VaultStore(this)
        MediaPlaybackService.ensureChannels(this)
        UsbDacManager.start(this)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(window.decorView) { _, insets ->
            val sys = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            NativeBridge.nativeUpdateInsets(sys.top, sys.bottom, sys.left, sys.right, ime.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(window.decorView)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!NativeBridge.nativeOnBackPressed()) {
                    moveTaskToBack(true)
                }
            }
        })

        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        runCatching { NativeBridge.nativeSetAppInBackground(false) }
    }

    override fun onPause() {
        if (!MediaPlaybackService.shuttingDown) {
            runCatching { NativeBridge.nativeFlushState() }
        }
        super.onPause()
    }

    override fun onStop() {
        if (!MediaPlaybackService.shuttingDown) {
            runCatching { NativeBridge.nativeFlushState() }
            runCatching { NativeBridge.nativeSetAppInBackground(true) }
        }
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_OPEN_NOW_PLAYING, false) == true) {
            intent.removeExtra(EXTRA_OPEN_NOW_PLAYING)
            window.decorView.post {
                runCatching { NativeBridge.nativeOpenNowPlaying() }
            }
        }
        forwardDeepLink(intent)
    }

    private fun forwardDeepLink(intent: Intent?) {
        val url = intent?.dataString ?: return
        if (intent.action == Intent.ACTION_VIEW) {
            window.decorView.post {
                runCatching { NativeBridge.nativeOnDeepLink(url) }
            }
        }
    }

    private fun prefs() = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun copyUriToCache(uri: Uri): String? {
        return runCatching {
            val dir = File(cacheDir, "picked").apply { mkdirs() }
            val name = queryDisplayName(uri) ?: "file_${System.currentTimeMillis()}"
            val safeName = name.replace(Regex("[^A-Za-z0-9._ -]"), "_")
            val dest = File(dir, safeName)
            contentResolver.openInputStream(uri)?.use { input ->
                dest.outputStream().use { output -> input.copyTo(output) }
            } ?: return null
            dest.absolutePath
        }.getOrNull()
    }

    private fun queryDisplayName(uri: Uri): String? {
        return contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }

    // ------------------------------------------------------------------ JNI-called helpers

    @Suppress("unused")
    fun launchLoginWebView(reqId: Long, startUrl: String, homePrefix: String, cookieName: String) {
        runOnUiThread {
            val intent = Intent(this, LoginWebViewActivity::class.java).apply {
                putExtra(LoginWebViewActivity.EXTRA_REQ_ID, reqId)
                putExtra(LoginWebViewActivity.EXTRA_MODE, LoginWebViewActivity.MODE_LOGIN)
                putExtra(LoginWebViewActivity.EXTRA_START_URL, startUrl)
                putExtra(LoginWebViewActivity.EXTRA_HOME_PREFIX, homePrefix)
                putExtra(LoginWebViewActivity.EXTRA_COOKIE_NAME, cookieName)
            }
            webViewLauncher.launch(intent)
        }
    }

    @Suppress("unused")
    fun launchTurnstileWebView(reqId: Long, challengeUrl: String) {
        runOnUiThread {
            val intent = Intent(this, LoginWebViewActivity::class.java).apply {
                putExtra(LoginWebViewActivity.EXTRA_REQ_ID, reqId)
                putExtra(LoginWebViewActivity.EXTRA_MODE, LoginWebViewActivity.MODE_TURNSTILE)
                putExtra(LoginWebViewActivity.EXTRA_START_URL, challengeUrl)
            }
            webViewLauncher.launch(intent)
        }
    }

    @Suppress("unused")
    fun vaultGet(key: String): ByteArray? = vault.get(key)

    @Suppress("unused")
    fun vaultSet(key: String, secret: ByteArray): Boolean = vault.set(key, secret)

    @Suppress("unused")
    fun vaultDelete(key: String) = vault.delete(key)

    @Suppress("unused")
    fun mediaUpdateMetadata(title: String, artist: String, album: String, durationMs: Long, coverPath: String) {
        if (MediaPlaybackService.shuttingDown) return
        MediaPlaybackService.dispatchMetadata(title, artist, album, durationMs, coverPath)
    }

    @Suppress("unused")
    fun mediaUpdatePlayback(
        stateCode: Int,
        positionMs: Long,
        speed: Float,
        shuffle: Boolean,
        repeatCode: Int,
        liked: Boolean,
    ) {
        if (MediaPlaybackService.shuttingDown) return
        if (stateCode == 2 && !notifPermRequested && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifPermRequested = true
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                runOnUiThread { simplePermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
            }
        }
        MediaPlaybackService.updatePendingPlayback(stateCode, positionMs, speed, shuffle, repeatCode, liked)
        if (MediaPlaybackService.activeInstance != null) {
            MediaPlaybackService.dispatchPlayback(stateCode, positionMs, speed, shuffle, repeatCode, liked)
        } else if (stateCode == 2) {
            val intent = Intent(this, MediaPlaybackService::class.java).apply {
                action = MediaPlaybackService.CMD_PLAYBACK
                putExtra(MediaPlaybackService.EXTRA_STATE, stateCode)
                putExtra(MediaPlaybackService.EXTRA_POSITION_MS, positionMs)
                putExtra(MediaPlaybackService.EXTRA_SPEED, speed)
                putExtra(MediaPlaybackService.EXTRA_SHUFFLE, shuffle)
                putExtra(MediaPlaybackService.EXTRA_REPEAT, repeatCode)
                putExtra(MediaPlaybackService.EXTRA_LIKED, liked)
            }
            runCatching { ContextCompat.startForegroundService(this, intent) }
        }
    }

    @Suppress("unused")
    fun clipboardSet(text: String) {
        runOnUiThread {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Aeri", text))
        }
    }

    @Suppress("unused")
    fun clipboardGet(): String? {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = cm.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        return clip.getItemAt(0).coerceToText(this)?.toString()
    }

    @Suppress("unused")
    fun openUrl(url: String): Boolean {
        return runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
            true
        }.getOrDefault(false)
    }

    @Suppress("unused")
    fun setAwake(mode: Int) {
        runOnUiThread {
            if (mode == 2) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            if (mode >= 1) {
                if (wakeLock == null) {
                    val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "aeri:playback")
                }
                if (wakeLock?.isHeld == false) {
                    wakeLock?.acquire(60 * 60 * 1000L)
                }
            } else {
                if (wakeLock?.isHeld == true) {
                    wakeLock?.release()
                }
            }
        }
    }

    @Suppress("unused", "UNUSED_PARAMETER")
    fun notifySong(title: String, artist: String, coverPath: String) {
        // Android uses the single MediaStyle notification managed by MediaPlaybackService.
    }

    @Suppress("unused")
    fun setMulticastLock(enabled: Boolean) {
        runOnUiThread {
            if (enabled) {
                if (Build.VERSION.SDK_INT >= 37) {
                    val perm = "android.permission.ACCESS_LOCAL_NETWORK"
                    if (ContextCompat.checkSelfPermission(this, perm) != PackageManager.PERMISSION_GRANTED) {
                        simplePermLauncher.launch(perm)
                    }
                }
                if (multicastLock == null) {
                    val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                    multicastLock = wm.createMulticastLock("aeri:cast").apply { setReferenceCounted(false) }
                }
                if (multicastLock?.isHeld == false) {
                    multicastLock?.acquire()
                }
            } else {
                if (multicastLock?.isHeld == true) {
                    multicastLock?.release()
                }
            }
        }
    }

    @Suppress("unused")
    fun setSoftInputVisible(visible: Boolean) {
        runOnUiThread {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            val view = currentFocus ?: window.decorView
            if (visible) {
                imm.showSoftInput(view, 0)
            } else {
                imm.hideSoftInputFromWindow(view.windowToken, 0)
            }
        }
    }

    @Suppress("unused")
    fun requestRecordAudioPermission(reqId: Long) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            NativeBridge.nativeOnPermissionResult(reqId, true)
            return
        }
        runOnUiThread {
            pendingPermReqId.set(reqId)
            recordAudioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    @Suppress("unused")
    fun pickFolder(reqId: Long) {
        runOnUiThread {
            pendingPickerReqId.set(reqId)
            pickFolderLauncher.launch(null)
        }
    }

    @Suppress("unused")
    fun pickFile(reqId: Long, mimeFilter: String, multiple: Boolean) {
        runOnUiThread {
            pendingPickerReqId.set(reqId)
            val mimes = arrayOf(mimeFilter.ifEmpty { "*/*" })
            if (multiple) {
                pickMultipleFilesLauncher.launch(mimes)
            } else {
                pickSingleFileLauncher.launch(mimes)
            }
        }
    }

    @Suppress("unused")
    fun saveFileBytes(reqId: Long, suggestedName: String, mimeType: String, data: ByteArray) {
        runOnUiThread {
            pendingPickerReqId.set(reqId)
            pendingSaveBytes = data
            pendingSaveMime = mimeType.ifEmpty { "*/*" }
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = pendingSaveMime
                putExtra(Intent.EXTRA_TITLE, suggestedName)
            }
            saveFileLauncher.launch(intent)
        }
    }

    @Suppress("unused")
    fun publishDownloadToMusic(localPath: String, relSubpath: String, mimeType: String): String? {
        val src = File(localPath)
        if (!src.exists()) return null
        val customTree = prefs().getString(PREF_DOWNLOADS_TREE_URI, null)
        if (!customTree.isNullOrEmpty()) {
            return runCatching {
                val root = DocumentFile.fromTreeUri(this, Uri.parse(customTree)) ?: return null
                val parts = relSubpath.split("/").filter { it.isNotEmpty() }
                if (parts.isEmpty()) return null
                var dir = root
                for (i in 0 until parts.size - 1) {
                    dir = dir.findFile(parts[i]) ?: dir.createDirectory(parts[i]) ?: return null
                }
                val fileName = parts.last()
                dir.findFile(fileName)?.delete()
                val doc = dir.createFile(mimeType, fileName) ?: return null
                FileInputStream(src).use { input ->
                    contentResolver.openOutputStream(doc.uri)?.use { output -> input.copyTo(output) }
                }
                doc.uri.toString()
            }.getOrNull()
        }

        // Default: publish into public Music/Aeri via MediaStore
        return runCatching {
            val clean = relSubpath.trimStart('/')
            val slash = clean.lastIndexOf('/')
            val subDir = if (slash >= 0) "Music/Aeri/${clean.substring(0, slash)}" else "Music/Aeri"
            val displayName = if (slash >= 0) clean.substring(slash + 1) else clean
            deleteFromMediaStore(subDir, displayName)
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Audio.Media.MIME_TYPE, mimeType)
                put(MediaStore.Audio.Media.RELATIVE_PATH, subDir)
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            FileInputStream(src).use { input ->
                contentResolver.openOutputStream(uri)?.use { output -> input.copyTo(output) }
            }
            values.clear()
            values.put(MediaStore.Audio.Media.IS_PENDING, 0)
            contentResolver.update(uri, values, null, null)
            uri.toString()
        }.getOrNull()
    }

    @Suppress("unused")
    fun deletePublishedDownload(relSubpath: String) {
        val customTree = prefs().getString(PREF_DOWNLOADS_TREE_URI, null)
        if (!customTree.isNullOrEmpty()) {
            runCatching {
                var dir = DocumentFile.fromTreeUri(this, Uri.parse(customTree)) ?: return
                val parts = relSubpath.split("/").filter { it.isNotEmpty() }
                for (i in 0 until parts.size - 1) {
                    dir = dir.findFile(parts[i]) ?: return
                }
                dir.findFile(parts.last())?.delete()
            }
            return
        }
        val clean = relSubpath.trimStart('/')
        val slash = clean.lastIndexOf('/')
        val subDir = if (slash >= 0) "Music/Aeri/${clean.substring(0, slash)}" else "Music/Aeri"
        val displayName = if (slash >= 0) clean.substring(slash + 1) else clean
        deleteFromMediaStore(subDir, displayName)
    }

    private fun deleteFromMediaStore(relativePath: String, displayName: String) {
        runCatching {
            val sel = "${MediaStore.Audio.Media.RELATIVE_PATH}=? AND ${MediaStore.Audio.Media.DISPLAY_NAME}=?"
            contentResolver.delete(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                sel,
                arrayOf("$relativePath/", displayName),
            )
            contentResolver.delete(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                sel,
                arrayOf(relativePath, displayName),
            )
        }
    }

    @Suppress("unused")
    fun configureUsbDac(deviceId: Int, sampleRate: Int): Long =
        UsbDacManager.configureForRate(this, deviceId, sampleRate)

    @Suppress("unused")
    fun clearUsbDac() {
        UsbDacManager.clearPreferred(this)
    }

    @Suppress("unused")
    fun shareLogFile(content: String) {
        runOnUiThread {
            runCatching {
                val dir = File(cacheDir, "logs").apply { mkdirs() }
                val outFile = File(dir, "aeri-logs.txt")
                val header = buildString {
                    appendLine("=== Aeri Mobile Diagnostic Log ===")
                    appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
                    appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                    appendLine()
                }
                outFile.writeText(header + content)
                val uri = androidx.core.content.FileProvider.getUriForFile(
                    this,
                    "${packageName}.fileprovider",
                    outFile,
                )
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, "Aeri Mobile Logs")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(send, "Aeri Logs"))
            }.onFailure {
                AeriLog.w("Activity", "shareLogFile failed: ${it.message}")
            }
        }
    }

    override fun onDestroy() {
        if (activeActivity?.get() === this) {
            activeActivity = null
        }
        val closingApp = isFinishing ||
            (!isChangingConfigurations && MediaPlaybackService.activeInstance == null) ||
            MediaPlaybackService.shuttingDown
        AeriLog.i(
            "Activity",
            "onDestroy closingApp=$closingApp isFinishing=$isFinishing changingCfg=$isChangingConfigurations svcActive=${MediaPlaybackService.activeInstance != null} shuttingDown=${MediaPlaybackService.shuttingDown}",
        )
        if (closingApp) {
            MediaPlaybackService.stopForShutdown(this)
            runCatching { NativeBridge.nativeShutdown() }
        }
        UsbDacManager.stop(this)
        UsbDacManager.clearPreferred(this)
        if (wakeLock?.isHeld == true) wakeLock?.release()
        if (multicastLock?.isHeld == true) multicastLock?.release()
        super.onDestroy()
        if (closingApp) {
            MediaPlaybackService.scheduleCleanExit(150L)
        }
    }

    companion object {
        const val EXTRA_OPEN_NOW_PLAYING = "open_now_playing"
        private const val PREFS_NAME = "aeri_prefs"
        private const val PREF_DOWNLOADS_TREE_URI = "custom_downloads_tree_uri"

        @Volatile var activeActivity: java.lang.ref.WeakReference<MainActivity>? = null

        fun finishForShutdown() {
            val act = activeActivity?.get() ?: return
            act.runOnUiThread {
                if (!act.isFinishing && !act.isDestroyed) {
                    runCatching { act.finishAndRemoveTask() }
                }
            }
        }

        init {
            System.loadLibrary("c++_shared")
            System.loadLibrary("ytm_rs")
        }
    }
}
