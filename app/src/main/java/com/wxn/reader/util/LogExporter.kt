package com.wxn.reader.util

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.wxn.base.util.Logger
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 诊断版专用：把滚动日志合并成一个 txt，一份放进「下载」目录（Android 10+），
 * 同时弹出系统分享面板（可直接发微信 / QQ / 邮件 / 存到文件）。
 */
object LogExporter {

    /** @return 导出结果的说明文字（用于 Toast），失败返回错误信息。 */
    fun exportAndShare(context: Context): String {
        val tree = Logger.fileLogTree ?: return "日志未启用（仅诊断版本有日志）"
        tree.flushBlocking()
        val files = tree.logFiles()
        if (files.isEmpty()) return "还没有日志"

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val name = "HandyReader_log_$stamp.txt"
        val dir = File(context.cacheDir, "shared_logs").apply {
            mkdirs()
            // 只保留最近一次导出，避免占空间
            listFiles()?.forEach { it.delete() }
        }
        val out = File(dir, name)
        out.bufferedWriter(Charsets.UTF_8).use { w ->
            w.write("# HandyReader diagnostic log\n")
            w.write("# exported=${Date()} device=${Build.MANUFACTURER} ${Build.MODEL} SDK${Build.VERSION.SDK_INT}\n")
            w.write("# package=${context.packageName}\n\n")
            for (f in files) {
                w.write("# ---- ${f.name} ----\n")
                f.bufferedReader(Charsets.UTF_8).use { it.copyTo(w) }
            }
        }

        var savedToDownload = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            savedToDownload = runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(MediaStore.Downloads.RELATIVE_PATH, "Download")
                }
                val uri = context.contentResolver.insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
                ) ?: error("insert returned null")
                context.contentResolver.openOutputStream(uri)?.use { os ->
                    out.inputStream().use { it.copyTo(os) }
                }
                true
            }.getOrElse {
                Logger.e("LogExporter save to Download failed", it)
                false
            }
        }

        runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", out)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, name)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(
                Intent.createChooser(send, "发送日志").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure { Logger.e("LogExporter share failed", it) }

        return if (savedToDownload) "日志已保存到「下载」目录：$name" else "日志已生成：$name"
    }
}
