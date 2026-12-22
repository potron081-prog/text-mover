package com.example.aiapp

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
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences("ai_prefs", MODE_PRIVATE)

        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 48, 32, 48)
        }

        val keyInput = EditText(this).apply {
            hint = "API Key (ProxyAPI / OpenAI)"
            setText(prefs.getString("api_key", ""))
        }

        val baseUrlInput = EditText(this).apply {
            hint = "Base URL (по умолчанию https://api.proxyapi.ru/openai/v1)"
            setText(prefs.getString("base_url", "https://api.proxyapi.ru/openai/v1"))
        }

        val modelInput = EditText(this).apply {
            hint = "Model (например, gpt-4o)"
            setText(prefs.getString("model", "gpt-4o"))
        }

        val promptInput = EditText(this).apply {
            hint = "Напиши запрос..."
            minLines = 3
        }

        val sendBtn = Button(this).apply { text = "Отправить" }
        val clearBtn = Button(this).apply { text = "Очистить ответ" }

        val outputView = TextView(this).apply {
            text = "Ответ появится здесь"
            setPadding(0, 24, 0, 0)
            textIsSelectable = true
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
            outputView.text = ""
        }

        sendBtn.setOnClickListener {
            val apiKey = keyInput.text.toString().trim()
            val baseUrl = baseUrlInput.text.toString().trim().trimEnd('/')
                .ifEmpty { "https://api.proxyapi.ru/openai/v1" }
            val model = modelInput.text.toString().trim().ifEmpty { "gpt-4o" }
            val prompt = promptInput.text.toString().trim()

            if (apiKey.isEmpty() || prompt.isEmpty()) {
                outputView.text = "Заполни API Key и запрос"
                return@setOnClickListener
            }

            prefs.edit()
                .putString("api_key", apiKey)
                .putString("base_url", baseUrl)
                .putString("model", model)
                .apply()

            sendBtn.isEnabled = false
            outputView.text = "Думаю..."

            lifecycleScope.launch {
                val reply = askChatCompletions(baseUrl, apiKey, model, prompt)
                outputView.text = reply
                sendBtn.isEnabled = true
            }
        }
    }

    private suspend fun askChatCompletions(
        baseUrl: String,
        apiKey: String,
        model: String,
        prompt: String
    ): String = withContext(Dispatchers.IO) {
        try {
            val url = URL("$baseUrl/chat/completions")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Authorization", "Bearer $apiKey")
                setRequestProperty("Content-Type", "application/json")
                doOutput = true
                connectTimeout = 20000
                readTimeout = 45000
            }

            val body = JSONObject().apply {
                put("model", model)
                put("messages", JSONArray().apply {
                    put(JSONObject().put("role", "user").put("content", prompt))
                })
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(body.toString())
                writer.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val rawText = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            conn.disconnect()

            if (code !in 200..299) {
                return@withContext "HTTP $code: $rawText"
            }

            val json = JSONObject(rawText)
            json.getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .getString("content")
                .trim()
        } catch (e: Exception) {
            "Ошибка: ${e.message ?: e.javaClass.simpleName}"
        }
    }
}
