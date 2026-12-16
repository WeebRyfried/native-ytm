package com.nativeytm.phone

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import android.webkit.CookieManager
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import com.nativeytm.core.Core
import com.nativeytm.core.Native
import com.nativeytm.player.AudioOut
import com.nativeytm.player.PlaybackService
import java.io.File
import java.security.KeyStore
import java.util.TimeZone
import java.util.zip.ZipFile
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** What the engine asks of Android (core/src/host.rs), and what Android tells it. */
object Phone : Native.Host {
    private lateinit var app: Context
    private val main = Handler(Looper.getMainLooper())

    /** The activity on screen, for what needs one. */
    var activity: Activity? = null

    /** Opens the folder picker; set by the activity. */
    var pickFolder: (() -> Unit)? = null

    fun start(context: Context) {
        app = context.applicationContext
        val config = File(app.filesDir, "config").apply { mkdirs() }
        val cache = File(app.filesDir, "cache").apply { mkdirs() }
        val programs = File(app.applicationInfo.nativeLibraryDir.orEmpty())
        unpackTools(File(app.filesDir, "bin"), programs)
        watchNetwork()
        watchMusic()
        val offset = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000
        Native.start(this, config.path, cache.path, programs.path, AudioOut.rate, offset)
    }

    /**
     * yt-dlp and the Python that runs it, put where the engine looks
     * (core/src/ytdlp.rs) the first time, and after an update of the app.
     * On a thread of its own: the first song does not wait for them.
     */
    private fun unpackTools(bin: File, programs: File) = Thread({
        try {
            bin.mkdirs()
            val home = File(bin, "python")
            val packed = File(programs, "libpythonhome.so")
            val stamp = File(bin, "python.stamp")
            val version = "${packed.length()}"
            if (packed.isFile && (!stamp.isFile || stamp.readText() != version)) {
                val fresh = File(bin, "python.new").apply { deleteRecursively() }
                ZipFile(packed).use { zip ->
                    for (entry in zip.entries()) {
                        val to = File(fresh, entry.name)
                        check(to.canonicalPath.startsWith(fresh.canonicalPath + File.separator)) { "a path outside" }
                        to.parentFile?.mkdirs()
                        zip.getInputStream(entry).use { from -> to.outputStream().use(from::copyTo) }
                    }
                }
                home.deleteRecursively()
                check(fresh.renameTo(home)) { "could not move Python into place" }
                stamp.writeText(version)
            }
            val ytdlp = File(bin, "yt-dlp")
            if (!ytdlp.isFile) {
                val part = File(bin, "yt-dlp.part")
                app.assets.open("yt-dlp").use { from -> part.outputStream().use(from::copyTo) }
                part.renameTo(ytdlp)
            }
        } catch (error: Exception) {
            Log.e("native-ytm", "unpacking yt-dlp: ${error.message}", error)
        }
    }, "unpack").start()

    // ---- From the engine ---------------------------------------------------------

    override fun state(slice: String, json: String) = Core.take(slice, json)

    /** An exception's message is the engine's error. */
    override fun call(name: String, arg: String): String? {
        when (name) {
            "audio" -> if (arg == "play") {
                AudioOut.play()
                main.post { PlaybackService.start(app) }
            } else {
                AudioOut.pause()
            }
            "seal" -> return seal(arg)
            "unseal" -> return unseal(arg)
            "open_url" -> start(Intent(Intent.ACTION_VIEW, arg.toUri()))
            "copy" -> main.post {
                app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Link", arg))
            }
            "free_space" -> return StatFs(app.filesDir.path).availableBytes.toString()
            // As the account's other devices see this one: the name it was given, else its model.
            "device" -> {
                val given = android.provider.Settings.Global.getString(app.contentResolver, android.provider.Settings.Global.DEVICE_NAME)
                val name = given?.takeIf { it.isNotBlank() } ?: android.os.Build.MODEL
                val tablet = app.resources.configuration.smallestScreenWidthDp >= 600
                return "$name\n${if (tablet) "tablet" else "phone"}"
            }
            "lyrics_check" -> return LyricsCheck.obtain(app, arg)
            "pick_folder" -> main.post { pickFolder?.invoke() }
            "install" -> install(File(arg))
            "island" -> main.post { Island.show(app, arg) }
            "signed_out" -> main.post { CookieManager.getInstance().removeAllCookies(null) }
            "background_thread" -> Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            else -> Log.w("native-ytm", "the engine asked for $name")
        }
        return null
    }

    private fun start(intent: Intent) = main.post {
        try {
            (activity ?: app).startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (error: Exception) {
            Log.w("native-ytm", "${intent.action}: ${error.message}")
        }
    }

    /** Android's installer asks the person, and installs it. */
    private fun install(apk: File) {
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", apk)
        start(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
        )
    }

    // ---- Secrets: sealed by a key that never leaves the phone's keystore ------------

    private const val KEY = "native-ytm"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
    }

    private fun seal(text: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(cipher.iv + cipher.doFinal(text.toByteArray()), Base64.NO_WRAP)
    }

    private fun unseal(sealed: String): String {
        val bytes = Base64.decode(sealed, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        return String(cipher.doFinal(bytes, 12, bytes.size - 12))
    }

    // ---- To the engine -----------------------------------------------------------

    private fun watchNetwork() {
        val manager = app.getSystemService(ConnectivityManager::class.java)
        fun tell(capabilities: NetworkCapabilities?) =
            Native.online(capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true)
        tell(manager.getNetworkCapabilities(manager.activeNetwork))
        manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = tell(capabilities)
            override fun onLost(network: Network) = tell(null)
        })
    }

    /** Songs added, changed or deleted: the folders are looked through again, once a burst settles. */
    private fun watchMusic() {
        val told = Runnable { Core.send("FoldersChanged") }
        val observer = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) {
                main.removeCallbacks(told)
                main.postDelayed(told, 2000)
            }
        }
        app.contentResolver.registerContentObserver(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, observer)
    }

    /** The permission that lets the engine read songs where they are. */
    val musicPermission =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

    fun canReadMusic() = ContextCompat.checkSelfPermission(app, musicPermission) == PackageManager.PERMISSION_GRANTED

    /** A folder picked, as the path it is at; null for one that is not on the phone's storage. */
    fun pathOf(tree: Uri): String? {
        if (tree.authority != "com.android.externalstorage.documents") return null
        val (volume, path) = DocumentsContract.getTreeDocumentId(tree).split(':', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        val root = if (volume == "primary") Environment.getExternalStorageDirectory() else File("/storage/$volume")
        return (if (path.isEmpty()) root else File(root, path)).path
    }
}
