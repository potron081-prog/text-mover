package com.example.aiapp

import android.content.Context
import android.os.Bundle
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
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : AppCompatActivity() {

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
            hint = "Напиши запрос..."
            minLines = 3
        }

        val sendBtn = Button(this).apply {
            text = "Отправить"
        }

        val clearBtn = Button(this).apply {
            text = "Очистить"
        }

        val outputView = TextView(this).apply {
            text = "Ответ появится здесь"
            setPadding(0, 24, 0, 0)
            setTextIsSelectable(true)
        }

        root.addView(keyInput)
        root.addView(baseUrlInput)
        root.addView(modelInput)
        root.addView(promptInput)
        root.addView(sendBtn)
        root.addView(clearBtn)
        root.addView(outputView)

        scroll.addView(root)
        setContentView(scroll)

        clearBtn.setOnClickListener {
            promptInput.setText("")
            outputView.text = "Ответ появится здесь"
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

            lifecycleScope.launch {
                val result = requestChatCompletion(baseUrl, apiKey, model, prompt)
                outputView.text = result
                sendBtn.isEnabled = true
            }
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

            val messages = JSONArray().put(
                JSONObject()
                    .put("role", "user")
                    .put("content", prompt)
            )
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
