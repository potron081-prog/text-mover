package com.example.aiapp

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private var lastSavedUri: Uri? = null
    private var lastSavedMime: String = "text/html"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences("ai_chat_prefs", Context.MODE_PRIVATE)

        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
        }

        val keyInput = EditText(this).apply {
            hint = "ProxyAPI Key"
            setText(prefs.getString("api_key", ""))
        }

        val baseUrlInput = EditText(this).apply {
            hint = "Base URL (по умолчанию https://api.proxyapi.ru/openai/v1)"
            setText(prefs.getString("base_url", "https://api.proxyapi.ru/openai/v1"))
        }

        val modelInput = EditText(this).apply {
            hint = "Model (например, gpt-4o-mini)"
            setText(prefs.getString("model", "gpt-4o-mini"))
        }

        val promptInput = EditText(this).apply {
            hint = "Напиши запрос (например: сделай калькулятор на одной странице)"
            minLines = 3
        }

        val buttonsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        val sendBtn = Button(this).apply {
            text = "Отправить"
        }

        val clearBtn = Button(this).apply {
            text = "Очистить"
        }

        val openFileBtn = Button(this).apply {
            text = "Открыть файл"
            isEnabled = false
        }

        buttonsRow.addView(sendBtn)
        buttonsRow.addView(clearBtn)
        buttonsRow.addView(openFileBtn)

        val outputView = TextView(this).apply {
            text = "Ответ появится здесь"
            setPadding(0, 24, 0, 0)
            setTextIsSelectable(true)
        }

        root.addView(keyInput)
        root.addView(baseUrlInput)
        root.addView(modelInput)
        root.addView(promptInput)
        root.addView(buttonsRow)
        root.addView(outputView)

        scroll.addView(root)
        setContentView(scroll)

        clearBtn.setOnClickListener {
            promptInput.setText("")
            outputView.text = "Ответ появится здесь"
            lastSavedUri = null
            openFileBtn.isEnabled = false
        }

        openFileBtn.setOnClickListener {
            val uri = lastSavedUri ?: return@setOnClickListener
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, lastSavedMime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching { startActivity(intent) }.onFailure {
                outputView.text = "${outputView.text}\n\nНе удалось открыть файл: ${it.message}"
            }
        }

        sendBtn.setOnClickListener {
            val apiKey = keyInput.text.toString().trim()
            val baseUrl = baseUrlInput.text.toString().trim().trimEnd('/')
            val model = modelInput.text.toString().trim()
            val prompt = promptInput.text.toString().trim()

            if (apiKey.isEmpty() || prompt.isEmpty()) {
                outputView.text = "Укажи API-ключ и запрос"
                return@setOnClickListener
            }

            prefs.edit()
                .putString("api_key", apiKey)
                .putString("base_url", baseUrl)
                .putString("model", model)
                .apply()

            outputView.text = "Загрузка..."
            sendBtn.isEnabled = false
            openFileBtn.isEnabled = false
            lastSavedUri = null

            lifecycleScope.launch {
                val result = requestChatCompletion(baseUrl, apiKey, model, prompt)
                val extracted = extractFileSpec(result)

                if (extracted != null) {
                    val (fileName, fileContent) = extracted
                    val saved = saveToDownloads(fileName, fileContent)
                    if (saved != null) {
                        lastSavedUri = saved.uri
                        lastSavedMime = saved.mimeType
                        openFileBtn.isEnabled = true
                        outputView.text = "Сохранён файл: Download/${saved.displayName}\n\n$result"
                    } else {
                        outputView.text = "Не удалось сохранить файл $fileName\n\n$result"
                    }
                } else {
                    outputView.text = result
                }

                sendBtn.isEnabled = true
            }
        }
    }

    private data class SavedFileInfo(
        val uri: Uri,
        val displayName: String,
        val mimeType: String
    )

    private fun extractFileSpec(text: String): Pair<String, String>? {
        val markerRegex = Regex(
            pattern = """(?ms)^\s*FILE:\s*([^\r\n]+)\s*\r?\n(?:```[a-zA-Z0-9_-]*\s*\r?\n)?(.*?)(?:\r?\n```|\z)"""
        )
        val match = markerRegex.find(text) ?: return null
        val rawName = match.groupValues[1].trim()
        val content = match.groupValues[2].trimEnd()
        if (rawName.isEmpty() || content.isEmpty()) return null
        return sanitizeFileName(rawName) to content
    }

    private fun sanitizeFileName(name: String): String {
        val base = name.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("""[^a-zA-Z0-9._-]"""), "_")
            .trim('.')
        return if (base.isEmpty()) "output.html" else base
    }

    private fun guessMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext == "html" || ext == "htm") return "text/html"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "text/plain"
    }

    private suspend fun saveToDownloads(fileName: String, content: String): SavedFileInfo? =
        withContext(Dispatchers.IO) {
            val mime = guessMimeType(fileName)
            val bytes = content.toByteArray(Charsets.UTF_8)

            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                        put(MediaStore.Downloads.MIME_TYPE, mime)
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }

                    val resolver = contentResolver
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: return@withContext null

                    resolver.openOutputStream(uri)?.use { out ->
                        out.write(bytes)
                        out.flush()
                    } ?: return@withContext null

                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)

                    SavedFileInfo(uri, fileName, mime)
                } else {
                    @Suppress("DEPRECATION")
                    val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    if (!dir.exists() && !dir.mkdirs()) return@withContext null
                    val file = File(dir, fileName)
                    FileOutputStream(file).use { out ->
                        out.write(bytes)
                        out.flush()
                    }
                    SavedFileInfo(Uri.fromFile(file), file.name, mime)
                }
            } catch (_: Exception) {
                null
            }
        }

    private suspend fun requestChatCompletion(
        baseUrl: String,
        apiKey: String,
        model: String,
        prompt: String
    ): String = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            val endpoint = if (baseUrl.endsWith("/chat/completions")) {
                baseUrl
            } else {
                "$baseUrl/chat/completions"
            }

            val url = URL(endpoint)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 30000
                readTimeout = 60000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Authorization", "Bearer $apiKey")
            }

            val systemPrompt =
                "Если пользователь просит создать файл, сайт или код страницы, верни его в формате:\n" +
                    "FILE: calculator.html\n" +
                    "<!DOCTYPE html>...\n" +
                    "без лишних пояснений внутри блока файла."

            val messages = JSONArray()
                .put(JSONObject().put("role", "system").put("content", systemPrompt))
                .put(JSONObject().put("role", "user").put("content", prompt))

            val payload = JSONObject()
                .put("model", model)
                .put("messages", messages)

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
                writer.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }

            if (code !in 200..299) {
                return@withContext "HTTP $code:\n$body"
            }

            val json = JSONObject(body)
            val choices = json.optJSONArray("choices")
            val content = choices
                ?.optJSONObject(0)
                ?.optJSONObject("message")
                ?.optString("content")

            if (!content.isNullOrEmpty()) content else body
        } catch (e: Exception) {
            "Ошибка: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            conn?.disconnect()
        }
    }
}
