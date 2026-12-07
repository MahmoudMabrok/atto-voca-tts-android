package com.mabrok.attovoca.app

import android.content.Context
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Downloads the CATT diacritization weights (encoder/decoder ONNX, ~82 MB) from the
 * official catt v2 release on first launch (same source the Python package auto-downloads
 * from). The zip is cached with resume; extraction is atomic per file.
 */
object Models {

    const val CATT_URL = "https://github.com/abjadai/catt/releases/download/v2/ed_model_onnx.zip"

    data class Progress(val file: String, val done: Long, val total: Long)

    @Synchronized
    fun ensureCatt(context: Context, destDir: File, onProgress: ((Progress) -> Unit)? = null): Boolean {
        val enc = File(destDir, "encoder.onnx")
        val dec = File(destDir, "decoder.onnx")
        if (enc.isFile && enc.length() > 0 && dec.isFile && dec.length() > 0) return true
        destDir.mkdirs()
        val zip = context.cacheDir.resolve("ed_model_onnx.zip")
        if (zip.isFile && !zipUsable(zip)) zip.delete()
        if (!zip.isFile) download(CATT_URL, zip)
        var done = 0L
        val total = java.util.zip.ZipFile(zip).use { zf ->
            entrySize(zf, "encoder.onnx") + entrySize(zf, "decoder.onnx")
        }
        java.util.zip.ZipFile(zip).use { zf ->
            for (name in listOf("encoder.onnx", "decoder.onnx")) {
                val part = destDir.resolve(name + ".part")
                val out = destDir.resolve(name)
                val e = zf.getEntry("ed_model/$name") ?: throw IOException("missing ed_model/$name")
                java.io.BufferedOutputStream(
                    FileOutputStream(part), 1 shl 18
                ).use { o ->
                    zf.getInputStream(e).use { i -> i.copyTo(o) }
                }
                part.setReadable(true)
                if (!part.renameTo(out)) out.delete()
                done += out.length()
                onProgress?.invoke(Progress(name, done, total))
            }
        }
        zip.delete()
        return enc.isFile && dec.isFile
    }

    private fun entrySize(zf: java.util.zip.ZipFile, name: String): Long =
        zf.getEntry("ed_model/$name")?.size ?: 0L

    private fun zipUsable(f: File): Boolean =
        try {
            java.util.zip.ZipFile(f).getEntry("ed_model/encoder.onnx") != null
        } catch (_: Exception) {
            false
        }

    private fun download(url: String, dest: File) {
        var conn: HttpURLConnection? = null
        try {
            val part = dest.resolveSibling(dest.name + ".part")
            var from = if (part.isFile) part.length() else 0L
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 30_000
                readTimeout = 60_000
                if (from > 0) setRequestProperty("Range", "bytes=$from-")
            }
            val code = conn.responseCode
            when {
                code == 416 -> {
                    // server says it has no more bytes: the partial is already complete
                    if (part.isFile) {
                        if (!part.renameTo(dest)) {
                            dest.delete()
                            part.copyTo(dest, overwrite = true)
                            part.delete()
                        }
                    }
                    return
                }
                code == 206 -> {
                    // resume: keep the partial and append
                    dest.delete()
                }
                code in 200..299 -> {
                    from = 0L
                    part.delete()
                    dest.delete()
                }
                else -> throw IOException("HTTP $code for $url")
            }
            val buf = ByteArray(1 shl 16)
            java.io.FileOutputStream(part, code == 206).use { out ->
                conn.inputStream.use { inp ->
                    var n: Int
                    while (inp.read(buf).also { n = it } != -1) {
                        out.write(buf, 0, n)
                    }
                }
            }
            if (!part.renameTo(dest)) {
                dest.delete()
                part.copyTo(dest, overwrite = true)
                part.delete()
            }
        } finally {
            conn?.disconnect()
        }
    }
}
