package com.wxn.bookread.ui.lru

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import com.wxn.base.ext.screenshot
import com.wxn.base.util.Logger
import com.wxn.bookread.data.beans.CacheStats
import com.wxn.bookread.data.beans.PageKey
import com.wxn.bookread.ui.ContentView

class PageBitmapCache(
    private val context: Context
) {
    // 使用LruCache自动管理内存
    private val memoryCache = object : LruCache<String, Bitmap>(getCacheSize()) {
        override fun sizeOf(key: String, bitmap: Bitmap): Int {
            return bitmap.byteCount
        }

        override fun entryRemoved(
            evicted: Boolean,
            key: String,
            oldValue: Bitmap,
            newValue: Bitmap?
        ) {
        }
    }

    // 缓存命中统计
    private var hitCount = 0
    private var missCount = 0

    /**
     * 获取缓存的bitmap
     */
    fun getBitmap(pageKey: PageKey): Bitmap? {
        val cacheKey = pageKey.toCacheKey()
        return memoryCache.get(cacheKey)?.also {
            hitCount++
            Logger.d("PageBitmapCache: Cache HIT for $cacheKey")
        } ?: run {
            missCount++
            Logger.d("PageBitmapCache: Cache MISS for $cacheKey")
            null
        }
    }

    /**
     * 缓存bitmap
     */
    fun putBitmap(pageKey: PageKey, bitmap: Bitmap) {
        val cacheKey = pageKey.toCacheKey()
        memoryCache.put(cacheKey, bitmap)
        Logger.d("PageBitmapCache: Cached $cacheKey")
    }

    /**
     * 预热缓存 - 提前创建可能需要的bitmap
     */
    fun preloadBitmap(pageKey: PageKey, contentView: ContentView): Bitmap? {
        return getBitmap(pageKey) ?: run {
            val bitmap = contentView.screenshot()
            if (bitmap != null) {
                putBitmap(pageKey, bitmap)
            }
            bitmap
        }
    }

    /**
     * 清空缓存
     */
    fun clearCache() {
        memoryCache.evictAll()
        hitCount = 0
        missCount = 0
    }

    /**
     * 获取缓存统计
     */
    fun getCacheStats(): CacheStats {
        return CacheStats(
            hitCount = hitCount,
            missCount = missCount,
            hitRate = if (hitCount + missCount > 0) {
                hitCount.toFloat() / (hitCount + missCount)
            } else 0f,
            memoryUsage = memoryCache.size(),
            maxSize = memoryCache.maxSize()
        )
    }

    /**
     * 缓存上限（字节）。
     *
     * 旧实现 `(availMem / 4).toInt()`：大内存手机在后台清理后 availMem 可达 8GB 以上，
     * availMem/4 超过 Int.MAX_VALUE（≈2.1GB），`toInt()` 溢出成负数，
     * `LruCache(maxSize <= 0)` 抛 IllegalArgumentException，翻页委托构造失败 → pageDelegate 为 null，
     * 滑动与点击翻页全部失效（只有中间点击呼出菜单可用）；重启 App 也不恢复，直到可用内存下降。
     *
     * 现在先在 Long 域计算并夹到 [MIN, MAX] 再转 Int。
     */
    private fun getCacheSize(): Int {
        val memInfo = ActivityManager.MemoryInfo()
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(memInfo)

        val avail = memInfo.availMem.coerceAtLeast(0L)
        val proposed = when {
            memInfo.totalMem >= 4L * 1024 * 1024 * 1024 -> avail / 4
            memInfo.totalMem >= 2L * 1024 * 1024 * 1024 -> avail / 6
            else -> avail / 8
        }
        return proposed.coerceIn(MIN_CACHE_BYTES, MAX_CACHE_BYTES).toInt()
    }

    private fun PageKey.toCacheKey(): String {
        return "${chapterIndex}_${pageIndex}_${contentHash}_${viewWidth}x${viewHeight}"
    }

    private companion object {
        const val MIN_CACHE_BYTES = 32L * 1024 * 1024
        const val MAX_CACHE_BYTES = 256L * 1024 * 1024
    }
}
