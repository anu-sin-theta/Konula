package app.redrive.telegram

import android.content.Context
import android.os.Build
import android.util.Base64
import app.redrive.BuildConfig
import app.redrive.storage.SecureStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Process-wide TDLib session: login state machine, request helper, and the two storage channels. */
object Telegram {
    const val MEDIA_TITLE = "Konula Media"
    const val DOCS_TITLE = "Konula Docs"
    // The app used to be called reDrive; channels made back then are found by their old titles and renamed.
    private const val LEGACY_MEDIA_TITLE = "reDrive Media"
    private const val LEGACY_DOCS_TITLE = "reDrive Docs"

    sealed interface Auth {
        data object Initializing : Auth
        data object NeedCredentials : Auth
        data object WaitPhone : Auth
        data class WaitQr(val link: String) : Auth
        data object WaitCode : Auth
        data class WaitPassword(val hint: String) : Auth
        data object Ready : Auth
        data object Closed : Auth
        data class Failed(val msg: String) : Auth
    }

    data class Channels(val media: Long, val docs: Long)

    class TdException(val code: Int, message: String) : Exception(message)

    /** A file moving between the phone and Telegram right now. */
    data class Transfer(val fileId: Int, val done: Long, val total: Long, val upload: Boolean)

    private val _transfers = MutableStateFlow<Map<Int, Transfer>>(emptyMap())
    val transfers: StateFlow<Map<Int, Transfer>> = _transfers

    private val _auth = MutableStateFlow<Auth>(Auth.Initializing)
    val auth: StateFlow<Auth> = _auth
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    @Volatile private var client: Client? = null
    private lateinit var appCtx: Context
    private val pending = ConcurrentHashMap<String, CompletableDeferred<TdApi.Message>>()
    private val channelsLock = Mutex()

    @Synchronized
    fun start(ctx: Context) {
        if (client != null) return
        appCtx = ctx.applicationContext
        if (credentials() == null) {
            _auth.value = Auth.NeedCredentials
            return
        }
        _auth.value = Auth.Initializing
        runCatching { Client.execute(TdApi.SetLogVerbosityLevel(1)) }
        client = Client.create({ onUpdate(it) }, null, null)
    }

    private fun onUpdate(o: TdApi.Object) {
        when (o) {
            is TdApi.UpdateAuthorizationState -> onAuth(o.authorizationState)
            is TdApi.UpdateFile -> {
                val f = o.file
                val total = f.size.takeIf { it > 0 } ?: f.expectedSize
                val t = when {
                    f.remote.isUploadingActive -> Transfer(f.id, f.remote.uploadedSize, total, true)
                    f.local.isDownloadingActive -> Transfer(f.id, f.local.downloadedSize, total, false)
                    else -> null
                }
                _transfers.update { m -> if (t != null) m + (f.id to t) else if (f.id in m) m - f.id else m }
            }
            is TdApi.UpdateMessageSendSucceeded ->
                pending.remove("${o.message.chatId}:${o.oldMessageId}")?.complete(o.message)
            is TdApi.UpdateMessageSendFailed ->
                pending.remove("${o.message.chatId}:${o.oldMessageId}")
                    ?.completeExceptionally(TdException(o.error.code, o.error.message))
        }
    }

    /** The user's own api_id/api_hash (entered in the app), or build-time defaults for developers. */
    private fun credentials(): Pair<Int, String>? {
        val store = SecureStore(appCtx)
        val id = store.get("tg_api_id")?.toIntOrNull() ?: BuildConfig.TELEGRAM_API_ID
        val hash = store.get("tg_api_hash") ?: BuildConfig.TELEGRAM_API_HASH
        return if (id != 0 && hash.isNotBlank()) id to hash else null
    }

    /** Saves credentials from my.telegram.org (encrypted) and starts the session. */
    fun saveCredentials(ctx: Context, apiId: Int, apiHash: String) {
        SecureStore(ctx.applicationContext).apply {
            put("tg_api_id", apiId.toString())
            put("tg_api_hash", apiHash.trim())
        }
        start(ctx)
    }

    private fun dbKey(): ByteArray {
        val store = SecureStore(appCtx)
        store.get("tg_dbkey")?.let { return Base64.decode(it, Base64.NO_WRAP) }
        val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
        store.put("tg_dbkey", Base64.encodeToString(key, Base64.NO_WRAP))
        return key
    }

    private fun onAuth(s: TdApi.AuthorizationState) {
        when (s) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> credentials()?.let { (apiId, apiHash) -> fire(
                TdApi.SetTdlibParameters(
                    false,
                    File(appCtx.filesDir, "tdlib-db").absolutePath,
                    File(appCtx.filesDir, "tdlib-files").absolutePath,
                    dbKey(), true, true, true, false,
                    apiId, apiHash,
                    "en", Build.MODEL, "Android ${Build.VERSION.RELEASE}", BuildConfig.VERSION_NAME,
                )
            ) } ?: run { _auth.value = Auth.NeedCredentials }
            is TdApi.AuthorizationStateWaitPhoneNumber -> _auth.value = Auth.WaitPhone
            is TdApi.AuthorizationStateWaitOtherDeviceConfirmation -> _auth.value = Auth.WaitQr(s.link)
            is TdApi.AuthorizationStateWaitCode -> _auth.value = Auth.WaitCode
            is TdApi.AuthorizationStateWaitPassword -> _auth.value = Auth.WaitPassword(s.passwordHint)
            is TdApi.AuthorizationStateReady -> _auth.value = Auth.Ready
            is TdApi.AuthorizationStateLoggingOut, is TdApi.AuthorizationStateClosing -> {}
            is TdApi.AuthorizationStateClosed -> { client = null; _auth.value = Auth.Closed }
            else -> _auth.value = Auth.Failed("This account needs a step the app doesn't support yet (registration, email or premium). Finish it in the official Telegram app first.")
        }
    }

    private fun fire(f: TdApi.Function<*>) {
        client?.send(f) { r -> if (r is TdApi.Error) _error.value = r.message }
    }

    fun loginWithApp() { _error.value = null; fire(TdApi.RequestQrCodeAuthentication(LongArray(0))) }
    fun submitPhone(phone: String) { _error.value = null; fire(TdApi.SetAuthenticationPhoneNumber(phone, null)) }
    fun submitCode(code: String) { _error.value = null; fire(TdApi.CheckAuthenticationCode(code)) }
    fun submitPassword(password: String) { _error.value = null; fire(TdApi.CheckAuthenticationPassword(password)) }

    fun logout() {
        fire(TdApi.LogOut())
        SecureStore(appCtx).apply { listOf("tg_media", "tg_docs", "tg_enabled").forEach(::remove) }
    }

    @Suppress("UNCHECKED_CAST")
    suspend fun <T : TdApi.Object> call(f: TdApi.Function<T>): T = suspendCancellableCoroutine { cont ->
        val c = client
        if (c == null) {
            cont.resumeWithException(IllegalStateException("Telegram is not connected"))
        } else {
            c.send(f) { r ->
                if (r is TdApi.Error) cont.resumeWithException(TdException(r.code, r.message))
                else cont.resume(r as T)
            }
        }
    }

    private fun floodWaitSeconds(e: TdException): Long? =
        if (e.code == 429) Regex("retry after (\\d+)").find(e.message ?: "")?.groupValues?.get(1)?.toLongOrNull() else null

    /** Like [call] but sleeps through Telegram's FLOOD_WAIT instead of failing (which also keeps the account safe). */
    suspend fun <T : TdApi.Object> callRetry(f: TdApi.Function<T>, tries: Int = 4): T {
        var n = 0
        while (true) {
            try {
                return call(f)
            } catch (e: TdException) {
                val wait = floodWaitSeconds(e)
                if (wait != null && n++ < tries) delay((wait + 1) * 1000) else throw e
            }
        }
    }

    /** Uploads go one at a time anyway; this also spaces them out so a big first backup doesn't look like a burst. */
    private const val MIN_GAP_MS = 1500L
    private val pace = Mutex()
    @Volatile private var lastSend = 0L

    /** Sends a message and suspends until Telegram has actually accepted (uploaded) it. */
    suspend fun sendAndAwait(chatId: Long, content: TdApi.InputMessageContent, tries: Int = 4): TdApi.Message {
        pace.withLock {
            val wait = lastSend + MIN_GAP_MS - System.currentTimeMillis()
            if (wait > 0) delay(wait)
            lastSend = System.currentTimeMillis()
        }
        var n = 0
        while (true) {
            val done = CompletableDeferred<TdApi.Message>()
            try {
                suspendCancellableCoroutine { cont ->
                    val c = client
                    if (c == null) {
                        cont.resumeWithException(IllegalStateException("Telegram is not connected"))
                    } else {
                        c.send(TdApi.SendMessage(chatId, null, null, null, null, content)) { r ->
                            if (r is TdApi.Error) {
                                cont.resumeWithException(TdException(r.code, r.message))
                            } else {
                                // Registered on TDLib's thread before any later update can be delivered.
                                pending["$chatId:${(r as TdApi.Message).id}"] = done
                                cont.resume(Unit)
                            }
                        }
                    }
                }
                return done.await()
            } catch (e: TdException) {
                val wait = floodWaitSeconds(e)
                if (wait != null && n++ < tries) delay((wait + 1) * 1000) else throw e
            }
        }
    }

    /** True once logged in; false if login is needed (or it didn't come up within the timeout). */
    suspend fun awaitReady(timeoutMs: Long = 60_000): Boolean =
        withTimeoutOrNull(timeoutMs) {
            auth.first { it is Auth.Ready || it is Auth.WaitPhone || it is Auth.Failed || it is Auth.Closed }
        } is Auth.Ready

    /** Finds (or creates once) the two private storage channels. */
    suspend fun ensureChannels(): Channels = channelsLock.withLock {
        val store = SecureStore(appCtx)
        suspend fun exists(id: Long) = runCatching { call(TdApi.GetChat(id)) }.isSuccess
        val m = store.get("tg_media")?.toLongOrNull()
        val d = store.get("tg_docs")?.toLongOrNull()
        suspend fun retitle(id: Long, title: String) {
            val chat = runCatching { call(TdApi.GetChat(id)) }.getOrNull() ?: return
            if (chat.title != title) runCatching { call(TdApi.SetChatTitle(id, title)) }
        }
        if (m != null && d != null && exists(m) && exists(d)) {
            retitle(m, MEDIA_TITLE); retitle(d, DOCS_TITLE)
            return Channels(m, d)
        }

        runCatching { call(TdApi.LoadChats(TdApi.ChatListMain(), 200)) }
        val ids = runCatching { call(TdApi.GetChats(TdApi.ChatListMain(), 200)).chatIds }.getOrDefault(LongArray(0))
        val channels = ids.toList().mapNotNull { runCatching { call(TdApi.GetChat(it)) }.getOrNull() }
            .filter { (it.type as? TdApi.ChatTypeSupergroup)?.isChannel == true }

        suspend fun findOrCreate(title: String, legacy: String): Long {
            channels.firstOrNull { it.title == title }?.let { return it.id }
            channels.firstOrNull { it.title == legacy }?.let { retitle(it.id, title); return it.id }
            return call(TdApi.CreateNewSupergroupChat(title, false, true, "Konula private storage", null, 0, false)).id
        }

        val media = findOrCreate(MEDIA_TITLE, LEGACY_MEDIA_TITLE)
        val docs = findOrCreate(DOCS_TITLE, LEGACY_DOCS_TITLE)
        store.put("tg_media", media.toString())
        store.put("tg_docs", docs.toString())
        Channels(media, docs)
    }
}
