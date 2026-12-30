package ru.zorn71.kris

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.weight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

private data class ChatMessage(val role: String, val content: String)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                KrisApp()
            }
        }
    }
}

@Composable
private fun KrisApp() {
    val context = LocalContext.current
    val preferences = remember {
        context.getSharedPreferences("kris_settings", Context.MODE_PRIVATE)
    }
    var backendUrl by remember {
        mutableStateOf(preferences.getString("backend_url", "").orEmpty())
    }
    var showSettings by remember { mutableStateOf(backendUrl.isBlank()) }
    var draft by remember { mutableStateOf("") }
    var messages by remember { mutableStateOf(listOf<ChatMessage>()) }
    var busy by remember { mutableStateOf(false) }
    var listening by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val client = remember {
        OkHttpClient.Builder().callTimeout(90, TimeUnit.SECONDS).build()
    }
    val player = remember { MediaPlayer() }

    val currentListening: (Boolean) -> Unit by rememberUpdatedState { listening = it }
    val currentDraft: (String) -> Unit by rememberUpdatedState { draft = it }
    val currentError: (String?) -> Unit by rememberUpdatedState { error = it }
    val recognizer = remember(context) {
        if (SpeechRecognizer.isRecognitionAvailable(context)) {
            SpeechRecognizer.createSpeechRecognizer(context)
        } else {
            null
        }
    }

    DisposableEffect(recognizer) {
        recognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = currentListening(true)
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = currentListening(false)
            override fun onError(errorCode: Int) {
                currentListening(false)
                currentError("Не удалось распознать речь. Попробуйте ещё раз.")
            }

            override fun onResults(results: Bundle?) {
                currentListening(false)
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    .orEmpty()
                if (text.isNotBlank()) currentDraft(text)
            }

            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        onDispose {
            recognizer?.destroy()
            player.release()
        }
    }

    val microphonePermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startListening(recognizer, currentListening, currentError)
        } else {
            error = "Для голосового ввода нужен доступ к микрофону."
        }
    }

    fun sendMessage() {
        val text = draft.trim()
        if (text.isEmpty() || busy) return
        if (!isValidBackendUrl(backendUrl)) {
            error = "Сначала укажите HTTPS-адрес backend в настройках."
            showSettings = true
            return
        }

        val history = (messages + ChatMessage("user", text)).takeLast(20)
        messages = history
        draft = ""
        busy = true
        error = null
        scope.launch {
            try {
                val answer = withContext(Dispatchers.IO) {
                    requestChat(client, backendUrl, history)
                }
                messages = history + ChatMessage("assistant", answer)
                val audio = withContext(Dispatchers.IO) {
                    requestSpeech(client, backendUrl, answer)
                }
                val audioFile = withContext(Dispatchers.IO) {
                    File(context.cacheDir, "kris-reply.mp3").apply { writeBytes(audio) }
                }
                player.reset()
                player.setDataSource(audioFile.absolutePath)
                player.setOnPreparedListener { it.start() }
                player.setOnCompletionListener {
                    it.reset()
                    audioFile.delete()
                }
                player.setOnErrorListener { mediaPlayer, _, _ ->
                    mediaPlayer.reset()
                    audioFile.delete()
                    error = "Ответ получен, но не удалось воспроизвести аудио."
                    true
                }
                player.prepareAsync()
            } catch (exception: Exception) {
                error = exception.message ?: "Не удалось связаться с Kris."
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(messages.size, busy) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFFF7F5FF))
            .imePadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("Kris", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Text("Ваш голосовой помощник", style = MaterialTheme.typography.bodyMedium)
            }
            TextButton(onClick = { showSettings = true }) {
                Text("Настройки")
            }
        }

        if (backendUrl.isBlank()) {
            Text(
                "Укажите адрес backend в настройках, чтобы начать разговор.",
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
            )
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(messages) { message ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = if (message.role == "user") {
                        Arrangement.End
                    } else {
                        Arrangement.Start
                    }
                ) {
                    Surface(
                        color = if (message.role == "user") Color(0xFFE6E1FF) else Color.White,
                        shape = RoundedCornerShape(18.dp),
                        shadowElevation = 1.dp,
                        modifier = Modifier.fillMaxWidth(0.88f)
                    ) {
                        Text(
                            text = message.content,
                            modifier = Modifier.padding(14.dp),
                            style = MaterialTheme.typography.bodyLarge
                        )
                    }
                }
            }
            if (busy) {
                item {
                    Row(
                        modifier = Modifier.padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(modifier = Modifier.padding(end = 12.dp))
                        Text("Kris думает и готовит голосовой ответ…")
                    }
                }
            }
        }

        error?.let {
            Text(
                text = it,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = {
                    error = null
                    if (ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.RECORD_AUDIO
                        ) == PackageManager.PERMISSION_GRANTED
                    ) {
                        startListening(recognizer, currentListening, currentError)
                    } else {
                        microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
                    }
                },
                enabled = !busy,
                shape = CircleShape
            ) {
                Text(if (listening) "Слушаю…" else "🎙")
            }
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Скажите или напишите…") },
                maxLines = 4,
                shape = RoundedCornerShape(24.dp)
            )
            Button(onClick = { sendMessage() }, enabled = !busy && draft.isNotBlank()) {
                Text("Отправить")
            }
        }
    }

    if (showSettings) {
        var urlDraft by remember(backendUrl) { mutableStateOf(backendUrl) }
        AlertDialog(
            onDismissRequest = { showSettings = false },
            title = { Text("Подключение") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("HTTPS-адрес вашего Kris backend")
                    OutlinedTextField(
                        value = urlDraft,
                        onValueChange = { urlDraft = it },
                        placeholder = { Text("https://kris.example.com") },
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val normalized = urlDraft.trim().trimEnd('/')
                    if (isValidBackendUrl(normalized)) {
                        backendUrl = normalized
                        preferences.edit().putString("backend_url", normalized).apply()
                        error = null
                        showSettings = false
                    } else {
                        error = "Введите корректный HTTPS URL, например https://kris.example.com"
                    }
                }) {
                    Text("Сохранить")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSettings = false }) {
                    Text("Отмена")
                }
            }
        )
    }
}

private fun startListening(
    recognizer: SpeechRecognizer?,
    onListening: (Boolean) -> Unit,
    onError: (String?) -> Unit
) {
    if (recognizer == null) {
        onError("На устройстве недоступно распознавание речи.")
        return
    }
    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(
            RecognizerIntent.EXTRA_LANGUAGE_MODEL,
            RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
        )
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ru-RU")
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
    }
    try {
        onListening(true)
        recognizer.startListening(intent)
    } catch (_: Exception) {
        onListening(false)
        onError("Не удалось запустить микрофон.")
    }
}

private fun isValidBackendUrl(value: String): Boolean {
    val uri = runCatching { Uri.parse(value) }.getOrNull() ?: return false
    return uri.scheme == "https" && !uri.host.isNullOrBlank()
}

private fun requestChat(
    client: OkHttpClient,
    baseUrl: String,
    messages: List<ChatMessage>
): String {
    val jsonMessages = JSONArray().apply {
        messages.forEach { message ->
            put(JSONObject().put("role", message.role).put("content", message.content))
        }
    }
    val body = JSONObject().put("messages", jsonMessages).toString()
    val request = Request.Builder()
        .url("$baseUrl/api/chat")
        .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
        .build()
    client.newCall(request).execute().use { response ->
        val responseText = response.body?.string().orEmpty()
        if (!response.isSuccessful) {
            val message = runCatching {
                JSONObject(responseText).optString("error")
            }.getOrNull().orEmpty()
            throw IllegalStateException(message.ifBlank { "Ошибка сервера (${response.code})." })
        }
        return JSONObject(responseText).getString("reply")
    }
}

private fun requestSpeech(
    client: OkHttpClient,
    baseUrl: String,
    text: String
): ByteArray {
    val body = JSONObject().put("text", text).toString()
    val request = Request.Builder()
        .url("$baseUrl/api/tts")
        .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
        .build()
    client.newCall(request).execute().use { response ->
        if (!response.isSuccessful) {
            throw IllegalStateException("Не удалось синтезировать голос (${response.code}).")
        }
        return response.body?.bytes()
            ?: throw IllegalStateException("Сервер вернул пустое аудио.")
    }
}
