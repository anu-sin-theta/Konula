package app.redrive.storage

import android.content.Context
import app.redrive.telegram.Telegram
import app.redrive.telegram.TelegramBackend
import java.io.File

object Backends {
    private val tg = HashMap<Long, TelegramBackend>()

    /** One instance per channel so the scanned folder tree is shared. */
    @Synchronized
    fun telegram(id: String, chatId: Long): TelegramBackend = tg.getOrPut(chatId) { TelegramBackend(id, chatId) }

    fun router(gh: StorageBackend?, channels: Telegram.Channels?): Router? =
        if (gh == null && channels == null) null
        else Router(gh, channels?.let { telegram("tg-media", it.media) }, channels?.let { telegram("tg-docs", it.docs) })

    /** For background work: starts Telegram if it was set up and waits for it to come up. */
    suspend fun build(ctx: Context, store: SecureStore): Router? {
        var channels: Telegram.Channels? = null
        if (store.get("tg_enabled") == "1") {
            Telegram.start(ctx)
            if (Telegram.awaitReady()) channels = runCatching { Telegram.ensureChannels() }.getOrNull()
        }
        return router(store.githubBackend(), channels)
    }

    /** Copies a picked/streamed file to cache under its real name (Telegram shows the local file's name). */
    fun stage(ctx: Context, name: String, open: () -> java.io.InputStream): File {
        val dir = File(ctx.cacheDir, "upload/${System.nanoTime()}").apply { mkdirs() }
        return File(dir, name).also { f -> open().use { input -> f.outputStream().use { input.copyTo(it) } } }
    }

    fun unstage(f: File) {
        f.delete()
        f.parentFile?.delete()
    }
}
