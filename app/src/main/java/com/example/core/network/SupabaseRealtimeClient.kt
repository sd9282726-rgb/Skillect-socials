package com.example.core.network

import android.util.Log
import com.example.core.config.AppConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

sealed class RealtimeEvent {
    data class NewMessage(val conversationId: String, val messageId: String) : RealtimeEvent()
    data class ConversationReadChanged(val conversationId: String) : RealtimeEvent()
    data class NewNotification(val recipientId: String) : RealtimeEvent()
    data object AccountStatusChanged : RealtimeEvent()
    data object FeedUpdated : RealtimeEvent()
}

class SupabaseRealtimeClient(
    private val okHttpClient: OkHttpClient,
    private val sessionStore: SessionStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _events = MutableSharedFlow<RealtimeEvent>(extraBufferCapacity = 32)
    val events: SharedFlow<RealtimeEvent> = _events.asSharedFlow()

    private var webSocket: WebSocket? = null
    private var heartbeatJob: Job? = null
    private var reconnectJob: Job? = null
    private var activeUserId: String? = null
    @Volatile private var connectionGeneration: Int = 0
    @Volatile private var authRejected: Boolean = false
    private var reconnectAttempt: Int = 0
    private val refCounter = AtomicInteger(1)

    fun connect(userId: String) {
        if (!AppConfig.isSupabaseConfigured || userId.isBlank()) return
        disconnect()
        authRejected = false
        activeUserId = userId
        openConnection(userId, connectionGeneration)
    }

    private fun openConnection(userId: String, generation: Int) {
        scope.launch {
            if (generation != connectionGeneration || activeUserId != userId) return@launch
            val session = sessionStore.currentSession()
            if (generation != connectionGeneration || activeUserId != userId) return@launch
            if (session.userId != userId || !session.accessToken.isJwtFormat()) {
                authRejected = true
                Log.w("SkillectRealtime", "Realtime connection skipped: no valid user JWT is available.")
                return@launch
            }
            val wsBase = AppConfig.supabaseUrl
                .replace("https://", "wss://")
                .replace("http://", "ws://")
            val url = "$wsBase/realtime/v1/websocket?apikey=${AppConfig.supabaseAnonKey}&vsn=1.0.0"
            // Realtime expects the project API key on the WebSocket URL.
            // Pass the signed-in user's JWT in each phx_join payload below, rather
            // than as an Authorization header on the upgrade request.
            val request = Request.Builder()
                .url(url)
                .build()
            webSocket = okHttpClient.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(ws: WebSocket, response: Response) {
                    scope.launch {
                        if (generation != connectionGeneration || activeUserId != userId) {
                            ws.close(1000, "Connection superseded")
                            return@launch
                        }
                        val latestSession = sessionStore.currentSession()
                        if (latestSession.userId != userId || !latestSession.accessToken.isJwtFormat()) {
                            authRejected = true
                            Log.w("SkillectRealtime", "Realtime channel join skipped: user JWT is missing or malformed.")
                            ws.close(1008, "Valid user token required")
                            return@launch
                        }
                        reconnectAttempt = 0
                        val token = latestSession.accessToken
                        joinChannel(ws, "realtime:public:messages", "messages", token)
                        joinChannel(ws, "realtime:public:conversation_reads", "conversation_reads", token)
                        joinChannel(ws, "realtime:public:conversation_reads_updates", "conversation_reads", token, changeEvent = "UPDATE")
                        joinChannel(ws, "realtime:public:notifications", "notifications", token, filter = "user_id=eq.$userId")
                        joinChannel(ws, "realtime:public:account_enforcements", "account_enforcements", token, filter = "user_id=eq.$userId")
                        joinChannel(ws, "realtime:public:account_enforcements_updates", "account_enforcements", token, filter = "user_id=eq.$userId", changeEvent = "UPDATE")
                        joinChannel(ws, "realtime:public:moderation_appeals", "moderation_appeals", token, filter = "user_id=eq.$userId")
                        joinChannel(ws, "realtime:public:moderation_appeals_updates", "moderation_appeals", token, filter = "user_id=eq.$userId", changeEvent = "UPDATE")
                        joinChannel(ws, "realtime:public:posts", "posts", token)
                        joinChannel(ws, "realtime:public:posts_updates", "posts", token, changeEvent = "UPDATE")
                        startHeartbeat(ws)
                    }
                }

                override fun onMessage(ws: WebSocket, text: String) {
                    if (generation == connectionGeneration) handleIncomingFrame(text)
                }

                override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                    if (response?.code == 401 || response?.code == 403) {
                        authRejected = true
                        Log.e("SkillectRealtime", "WebSocket authentication rejected (HTTP " + response.code + "); automatic retry stopped.")
                        return
                    }
                    Log.w("SkillectRealtime", "WebSocket closed: " + t.message)
                    scheduleReconnect(userId, generation)
                }

                override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                    if (!authRejected) scheduleReconnect(userId, generation)
                }
            })
        }
    }

    private fun scheduleReconnect(userId: String, generation: Int) {
        if (authRejected || generation != connectionGeneration || activeUserId != userId) return
        heartbeatJob?.cancel()
        heartbeatJob = null
        if (reconnectJob?.isActive == true) return
        val reconnectBackoffMs = longArrayOf(1_000L, 2_000L, 5_000L, 10_000L)
        val delayMs = reconnectBackoffMs[reconnectAttempt.coerceIn(0, reconnectBackoffMs.lastIndex)]
        reconnectAttempt = (reconnectAttempt + 1).coerceAtMost(reconnectBackoffMs.lastIndex)
        reconnectJob = scope.launch {
            delay(delayMs)
            if (generation == connectionGeneration && activeUserId == userId) {
                openConnection(userId, generation)
            }
        }
    }

    private fun joinChannel(
        ws: WebSocket,
        topic: String,
        table: String,
        accessToken: String,
        filter: String? = null,
        changeEvent: String = "INSERT",
    ) {
        val ref = refCounter.getAndIncrement().toString()
        val payload = JSONObject().apply {
            put("topic", topic)
            put("event", "phx_join")
            put(
                "payload",
                JSONObject().apply {
                    put(
                        "config",
                        JSONObject().apply {
                            put(
                                "postgres_changes",
                                JSONArray().put(
                                    JSONObject().apply {
                                        put("event", changeEvent)
                                        put("schema", "public")
                                        put("table", table)
                                        if (!filter.isNullOrBlank()) put("filter", filter)
                                    },
                                ),
                            )
                        },
                    )
                    if (accessToken.isNotBlank()) {
                        put("access_token", accessToken)
                    }
                },
            )
            put("ref", ref)
        }
        ws.send(payload.toString())
    }

    private fun startHeartbeat(ws: WebSocket) {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            var lastAccessToken = sessionStore.currentSession().accessToken
            val channelTopics = listOf(
                "realtime:public:messages",
                "realtime:public:conversation_reads",
                "realtime:public:conversation_reads_updates",
                "realtime:public:notifications",
                "realtime:public:account_enforcements",
                "realtime:public:account_enforcements_updates",
                "realtime:public:moderation_appeals",
                "realtime:public:moderation_appeals_updates",
                "realtime:public:posts",
                "realtime:public:posts_updates",
            )
            while (true) {
                delay(25_000L)
                val latestSession = sessionStore.currentSession()
                if (latestSession.userId != activeUserId || !latestSession.accessToken.isJwtFormat()) {
                    ws.close(1000, "Session changed")
                    return@launch
                }
                if (latestSession.accessToken != lastAccessToken) {
                    lastAccessToken = latestSession.accessToken
                    channelTopics.forEach { topic ->
                        val tokenUpdate = JSONObject().apply {
                            put("topic", topic)
                            put("event", "access_token")
                            put("payload", JSONObject().put("access_token", lastAccessToken))
                            put("ref", refCounter.getAndIncrement().toString())
                        }
                        ws.send(tokenUpdate.toString())
                    }
                }
                val ping = JSONObject().apply {
                    put("topic", "phoenix")
                    put("event", "heartbeat")
                    put("payload", JSONObject())
                    put("ref", refCounter.getAndIncrement().toString())
                }
                ws.send(ping.toString())
            }
        }
    }

    private fun handleIncomingFrame(raw: String) {
        try {
            val root = JSONObject(raw)
            val event = root.optString("event")
            if (event == "phx_reply") {
                val payload = root.optJSONObject("payload") ?: return
                val status = payload.optString("status")
                val reason = payload.optJSONObject("response")?.optString("reason").orEmpty()
                if (status == "error" && listOf("MalformedJWT", "JwtSignatureError", "Unauthorized").any { reason.contains(it, ignoreCase = true) }) {
                    authRejected = true
                    Log.e("SkillectRealtime", "Realtime rejected the user JWT; automatic reconnect stopped.")
                    webSocket?.close(1008, "Realtime authentication rejected")
                }
                return
            }
            if (event != "postgres_changes") return
            val payload = root.optJSONObject("payload") ?: return
            val data = payload.optJSONObject("data") ?: return
            val table = data.optString("table")
            val record = data.optJSONObject("record") ?: data.optJSONObject("old_record") ?: return

            when (table) {
                "messages" -> {
                    val convId = record.optString("conversation_id")
                    val msgId = record.optString("id")
                    if (convId.isNotBlank()) {
                        _events.tryEmit(RealtimeEvent.NewMessage(convId, msgId))
                    }
                }
                "conversation_reads" -> {
                    val convId = record.optString("conversation_id")
                    if (convId.isNotBlank()) _events.tryEmit(RealtimeEvent.ConversationReadChanged(convId))
                }
                "notifications" -> {
                    val recipientId = record.optString("user_id").ifBlank { record.optString("recipient_id") }
                    if (recipientId.isNotBlank()) {
                        _events.tryEmit(RealtimeEvent.NewNotification(recipientId))
                    }
                }
                "account_enforcements", "moderation_appeals" ->
                    _events.tryEmit(RealtimeEvent.AccountStatusChanged)
                "posts" -> _events.tryEmit(RealtimeEvent.FeedUpdated)
            }
        } catch (e: Exception) {
            Log.w("SkillectRealtime", "Malformed frame: ${e.message}")
        }
    }

    private fun String.isJwtFormat(): Boolean {
        val parts = split('.')
        return parts.size == 3 && parts.all { it.isNotBlank() }
    }

    fun disconnect() {
        connectionGeneration += 1
        activeUserId = null
        reconnectAttempt = 0
        reconnectJob?.cancel()
        reconnectJob = null
        heartbeatJob?.cancel()
        heartbeatJob = null
        webSocket?.close(1000, "Client disconnected")
        webSocket = null
    }
}
