package dev.amdl.mobile

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache

internal enum class CoverLimit(val mib: Int) {
    AUTO(0), SMALL(64), MEDIUM(256), LARGE(512);

    val label get() = if (this == AUTO) "自动" else "$mib MiB"

    companion object {
        fun read(value: Int) = entries.firstOrNull { it.mib == value } ?: AUTO
    }
}

// Keep one Coil cache per process. A new size takes effect on the next cold
// start so two writers never use the same directory during a preference change.
class MusicApplication : Application(), ImageLoaderFactory {
    internal val initialCoverLimit by lazy {
        CoverLimit.read(getSharedPreferences("appearance", 0).getInt("coverMiB", 0))
    }

    override fun newImageLoader(): ImageLoader {
        val builder = ImageLoader.Builder(this)
        val lowRam = runCatching {
            getSystemService(android.app.ActivityManager::class.java)?.isLowRamDevice == true
        }.getOrDefault(false)
        if (lowRam) builder.memoryCache {
            coil.memory.MemoryCache.Builder(this).maxSizePercent(0.10).build()
        }
        val limit = if (lowRam && initialCoverLimit == CoverLimit.AUTO) CoverLimit.SMALL else initialCoverLimit
        if (limit != CoverLimit.AUTO) builder.diskCache {
            DiskCache.Builder().directory(cacheDir.resolve("image_cache"))
                .maxSizeBytes(limit.mib * 1024L * 1024L).build()
        }
        return builder.build()
    }
}
