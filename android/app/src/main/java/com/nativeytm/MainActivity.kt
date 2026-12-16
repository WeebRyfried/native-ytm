package com.nativeytm

import android.Manifest
import android.app.SearchManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import com.nativeytm.core.Core
import com.nativeytm.phone.Phone
import com.nativeytm.ui.LookProvider
import com.nativeytm.ui.RowsProvider
import com.nativeytm.ui.Shell

class MainActivity : ComponentActivity() {
    private val folder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree: Uri? ->
        val path = tree?.let(Phone::pathOf)
        when {
            tree == null -> {}
            path == null -> Toast.makeText(this, "Choose a folder on this phone's own storage", Toast.LENGTH_LONG).show()
            else -> Core.send("AddLocalFolderPath", path)
        }
    }

    private val music = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) folder.launch(null)
        else Toast.makeText(this, "Native YTM needs to read your music to play it", Toast.LENGTH_LONG).show()
    }

    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        Phone.activity = this
        Phone.pickFolder = { if (Phone.canReadMusic()) folder.launch(null) else music.launch(Phone.musicPermission) }
        setContent { LookProvider { RowsProvider { Shell() } } }
        if (savedInstanceState == null) take(intent)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    /** The notification tapped, a link opened, text shared, or a voice search. */
    private fun take(intent: Intent) {
        when (intent.action) {
            Intent.ACTION_VIEW -> intent.dataString?.let { Core.send("Link", it) }
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)?.let { Core.send("Link", it) }
            "android.media.action.MEDIA_PLAY_FROM_SEARCH" ->
                intent.getStringExtra(SearchManager.QUERY)?.takeIf { it.isNotBlank() }?.let { Core.send("PlaySong", "query" to it, "artist" to null) }
        }
        if (intent.getBooleanExtra(OPEN_PLAYER, false) && Core.player.value.track != null) Core.send("FullView", true)
    }

    override fun onStart() {
        super.onStart()
        Core.send("Visible", true)
    }

    override fun onStop() {
        Core.send("Visible", false)
        super.onStop()
    }

    override fun onDestroy() {
        if (Phone.activity === this) {
            Phone.activity = null
            Phone.pickFolder = null
        }
        super.onDestroy()
    }

    companion object {
        const val OPEN_PLAYER = "com.nativeytm.OPEN_PLAYER"
    }
}
