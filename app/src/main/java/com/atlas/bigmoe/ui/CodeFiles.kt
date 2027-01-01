package com.atlas.bigmoe.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.core.content.ContextCompat
import android.content.ContentValues
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import com.atlas.bigmoe.engine.Server
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Code blocks and workspace files on the phone (v1.37): the name a code block is saved under, which
 * blocks can run (HTML/SVG in the phone's browser, Python on the PC), saving to Downloads, and
 * opening a page the server keeps at /run-page/... in the browser.
 */
object CodeFiles {
    private val FILE_NAMES = mapOf(
        "py" to "code.py", "python" to "code.py", "python3" to "code.py",
        "html" to "index.html", "htm" to "index.html",
        "js" to "script.js", "javascript" to "script.js",
        "ts" to "script.ts", "typescript" to "script.ts",
        "json" to "data.json",
        "ps1" to "script.ps1", "powershell" to "script.ps1",
        "sh" to "script.sh", "bash" to "script.sh", "zsh" to "script.sh", "shell" to "script.sh",
        "css" to "styles.css", "sql" to "query.sql",
        "yaml" to "config.yaml", "yml" to "config.yaml",
        "xml" to "data.xml", "svg" to "image.svg",
        "md" to "document.md", "markdown" to "document.md",
        "cpp" to "main.cpp", "c++" to "main.cpp", "cc" to "main.cpp", "cxx" to "main.cpp",
        "c" to "main.c",
        "cs" to "Program.cs", "csharp" to "Program.cs", "c#" to "Program.cs",
        "java" to "Main.java",
        "kt" to "Main.kt", "kotlin" to "Main.kt",
        "rs" to "main.rs", "rust" to "main.rs",
        "go" to "main.go",
    )

    /** The name a code block is saved under for its fenced language; snippet.txt when it names none known. */
    fun codeFileName(language: String?): String =
        FILE_NAMES[language.orEmpty().trim().lowercase()] ?: "snippet.txt"

    private val HTML_START = Regex("""^\s*(<!doctype\s+html|<html[\s>]|<svg[\s>])""", RegexOption.IGNORE_CASE)
    private val SVG_START = Regex("""^\s*(<\?xml[^>]*>\s*)?(<!--[\s\S]*?-->\s*)*<svg[\s>]""", RegexOption.IGNORE_CASE)
    private val HTML_TAG = Regex("""<html[\s>]""", RegexOption.IGNORE_CASE)

    /** An HTML or SVG block: named so, or, with no language named, starting as a page or drawing. */
    fun isPageBlock(language: String?, code: String): Boolean {
        val l = language.orEmpty().trim().lowercase()
        if (l == "html" || l == "htm" || l == "svg") return true
        if (l.isNotEmpty()) return false
        return HTML_START.containsMatchIn(code)
    }

    /** The language sent to the server for a page block: svg when it is a drawing, else html. */
    fun pageLanguage(language: String?, code: String): String {
        val l = language.orEmpty().trim().lowercase()
        if (l == "svg") return "svg"
        if (l.isEmpty() && SVG_START.containsMatchIn(code) && !HTML_TAG.containsMatchIn(code)) return "svg"
        return "html"
    }

    fun isPythonBlock(language: String?): Boolean =
        language.orEmpty().trim().lowercase() in setOf("python", "py", "python3")

    /** A workspace file that runs as a page: .html, .htm or .svg. */
    fun isPagePath(path: String): Boolean {
        val ext = path.substringAfterLast('.', "").lowercase()
        return ext == "html" || ext == "htm" || ext == "svg"
    }

    /** A workspace path's own file name, for saving it to Downloads. */
    fun baseName(path: String): String = path.substringAfterLast('/').substringAfterLast('\\').ifEmpty { "download" }

    /** Android 8-9 need the storage permission to write the public Downloads folder; Android 10+ does not. */
    fun needsStoragePermission(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 29 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED

    /**
     * Saves [bytes] as [name] in the phone's Downloads folder, as a conversation PDF is saved:
     * Android 10+ through MediaStore.Downloads (no permission), Android 8-9 in the public Downloads
     * folder (needs WRITE_EXTERNAL_STORAGE). Returns the saved file name.
     */
    suspend fun saveToDownloads(ctx: Context, name: String, bytes: ByteArray): String = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT >= 29) {
            val resolver = ctx.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw java.io.IOException("Downloads is not available.")
            try {
                resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: throw java.io.IOException("Could not write the file.")
                resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            } catch (t: Throwable) {
                resolver.delete(uri, null, null)
                throw t
            }
            val saved = resolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
            return@withContext saved ?: name
        }
        @Suppress("DEPRECATION")
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (!dir.exists() && !dir.mkdirs()) throw java.io.IOException("Downloads is not available.")
        val file = uniqueFile(dir, name)
        file.outputStream().use { it.write(bytes) }
        file.name
    }

    private fun uniqueFile(dir: File, name: String): File {
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var f = File(dir, name)
        var n = 1
        while (f.exists()) { f = File(dir, stem + " (" + n + ")" + ext); n++ }
        return f
    }

    /** Asks the server to keep a code block's page and opens it in the phone's browser. */
    suspend fun openCodePage(ctx: Context, code: String, language: String?) {
        val url = withContext(Dispatchers.IO) {
            val api = Server.api()
            api.serverUrl + api.codePage(code = code, language = pageLanguage(language, code))
        }
        openInBrowser(ctx, url)
    }

    /** Asks the server to serve a workspace HTML/SVG file and opens it in the phone's browser. */
    suspend fun openWorkspacePage(ctx: Context, conversationId: String, path: String) {
        val url = withContext(Dispatchers.IO) {
            val api = Server.api()
            api.serverUrl + api.codePage(conversationId = conversationId, path = path)
        }
        openInBrowser(ctx, url)
    }

    private suspend fun openInBrowser(ctx: Context, url: String) = withContext(Dispatchers.Main) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(intent)
    }

    fun toast(ctx: Context, text: String) = Toast.makeText(ctx, text, Toast.LENGTH_SHORT).show()

    fun newRunId(): String = "r" + System.currentTimeMillis().toString(36) + (1..6).map { ('a'..'z').random() }.joinToString("")
}
