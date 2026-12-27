package com.wxn.base.util

import android.util.Log
import timber.log.Timber
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * 诊断用的持久化文件日志（滚动）：把 Timber 的所有日志写到 [dir] 下。
 *
 * - 当前文件 `reader_log_0.txt`，超过 [maxFileBytes] 后滚动为 1、2 ...，最多保留 [maxFiles] 个；
 * - 单线程异步写入，不阻塞 UI 线程；
 * - 过滤掉每次手指移动都会刷出来的高频日志（ACTION_MOVE / onScroll），避免日志很快被冲掉。
 */
class FileLogTree(
    private val dir: File,
    private val maxFileBytes: Long = 3L * 1024 * 1024,
    private val maxFiles: Int = 3,
) : Timber.Tree() {

    private val executor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "FileLogTree").apply { isDaemon = true }
    }
    private val dateFormat = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    private var writer: BufferedWriter? = null
    private var currentSize = 0L
    private var flushScheduled = false

    init {
        dir.mkdirs()
    }

    private fun file(index: Int) = File(dir, "reader_log_$index.txt")

    override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
        if (message.contains("ACTION_MOVE") || message.endsWith("::onScroll()") ||
            message.contains("ContentTextView::drawPage") || message.contains("refreshVisibleRect")
        ) return
        val time = dateFormat.format(Date())
        val thread = Thread.currentThread().name
        val body = if (t != null) message + "\n" + Log.getStackTraceString(t) else message
        val line = "$time ${levelChar(priority)} [$thread] $body\n"
        try {
            executor.execute { write(line, priority >= Log.WARN) }
        } catch (_: Throwable) {
        }
    }

    private fun levelChar(priority: Int) = when (priority) {
        Log.VERBOSE -> 'V'
        Log.DEBUG -> 'D'
        Log.INFO -> 'I'
        Log.WARN -> 'W'
        Log.ERROR -> 'E'
        else -> 'A'
    }

    private fun write(line: String, forceFlush: Boolean) {
        try {
            var w = writer
            if (w == null) {
                val f = file(0)
                currentSize = if (f.exists()) f.length() else 0L
                w = BufferedWriter(OutputStreamWriter(FileOutputStream(f, true), Charsets.UTF_8))
                writer = w
            }
            w.write(line)
            currentSize += line.length
            if (forceFlush) {
                w.flush()
            } else if (!flushScheduled) {
                // 最迟 500ms 落盘一次，保证 app 卡死 / 被杀前的日志尽量不丢
                flushScheduled = true
                executor.schedule({
                    flushScheduled = false
                    try { writer?.flush() } catch (_: Throwable) {}
                }, 500, TimeUnit.MILLISECONDS)
            }
            if (currentSize > maxFileBytes) rotate()
        } catch (_: Throwable) {
            writer = null
        }
    }

    private fun rotate() {
        try {
            writer?.close()
        } catch (_: Throwable) {
        }
        writer = null
        file(maxFiles - 1).delete()
        for (i in maxFiles - 2 downTo 0) {
            val f = file(i)
            if (f.exists()) f.renameTo(file(i + 1))
        }
        currentSize = 0L
    }

    /** 同步把缓冲刷到磁盘（导出日志前调用）。 */
    fun flushBlocking() {
        try {
            executor.submit { try { writer?.flush() } catch (_: Throwable) {} }.get()
        } catch (_: Throwable) {
        }
    }

    /** 所有日志文件，按时间从旧到新。 */
    fun logFiles(): List<File> =
        (maxFiles - 1 downTo 0).map { file(it) }.filter { it.exists() && it.length() > 0 }
}
