package com.nativeytm

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.request.crossfade
import coil3.svg.SvgDecoder
import com.nativeytm.phone.Phone
import okio.Path.Companion.toOkioPath
import java.io.File

class App : Application(), SingletonImageLoader.Factory {
    override fun onCreate() {
        super.onCreate()
        Phone.start(this)
    }

    /** Artwork: beside the engine's own, so Settings counts and clears it as one. */
    override fun newImageLoader(context: PlatformContext) = ImageLoader.Builder(context)
        .components { add(SvgDecoder.Factory()) }
        .memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.15).build() }
        .diskCache { DiskCache.Builder().directory(File(filesDir, "cache/images/covers").toOkioPath()).maxSizeBytes(256L shl 20).build() }
        .crossfade(150)
        .build()
}
