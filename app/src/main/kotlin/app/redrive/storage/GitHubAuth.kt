package app.redrive.storage

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * GitHub App "Device Flow": no backend and no client secret.
 * The GitHub App must have Device Flow enabled, "Expire user authorization tokens" turned OFF
 * (refreshing needs a client secret), and Contents: read & write permission.
 */
object GitHubAuth {
    data class DeviceCode(
        val deviceCode: String,
        val userCode: String,
        val verificationUri: String,
        val interval: Int,
        val expiresIn: Int,
    )

    /** The login in progress, kept so a recreated app (or a process the system killed in the browser) can resume it. */
    fun savePending(store: SecureStore, dc: DeviceCode) {
        store.put("gh_pending", JSONObject().put("d", dc.deviceCode).put("u", dc.userCode).put("v", dc.verificationUri)
            .put("i", dc.interval).put("x", System.currentTimeMillis() + dc.expiresIn * 1000L).toString())
    }
    fun pending(store: SecureStore): DeviceCode? {
        val j = store.get("gh_pending")?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
        val left = (j.optLong("x") - System.currentTimeMillis()) / 1000
        if (left < 10) { store.remove("gh_pending"); return null }
        return DeviceCode(j.getString("d"), j.getString("u"), j.getString("v"), j.optInt("i", 5), left.toInt())
    }
    fun clearPending(store: SecureStore) = store.remove("gh_pending")

    data class Repo(val owner: String, val name: String, val isPrivate: Boolean, val branch: String)

    private suspend fun request(method: String, url: String, form: Map<String, String>? = null, token: String? = null): JSONObject =
        withContext(Dispatchers.IO) {
            val c = URL(url).openConnection() as HttpURLConnection
            try {
                c.requestMethod = method
                c.setRequestProperty("Accept", "application/json")
                if (token != null) {
                    c.setRequestProperty("Authorization", "Bearer $token")
                    c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                }
                if (form != null) {
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                    val body = form.entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }
                    c.outputStream.use { it.write(body.toByteArray()) }
                }
                val stream = if (c.responseCode in 200..299) c.inputStream else c.errorStream
                JSONObject(stream?.use { String(it.readBytes()) } ?: "{}")
            } finally {
                c.disconnect()
            }
        }


    /** JSON call that also reports the HTTP status (repo creation answers 422 when the name exists, 403 without permission). */
    private suspend fun json(method: String, url: String, token: String, body: JSONObject? = null): Pair<Int, JSONObject> =
        withContext(Dispatchers.IO) {
            val c = URL(url).openConnection() as HttpURLConnection
            try {
                c.requestMethod = method
                c.setRequestProperty("Accept", "application/vnd.github+json")
                c.setRequestProperty("Authorization", "Bearer $token")
                c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                if (body != null) {
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "application/json")
                    c.outputStream.use { it.write(body.toString().toByteArray()) }
                }
                val code = c.responseCode
                val text = (if (code in 200..299) c.inputStream else c.errorStream)?.use { String(it.readBytes()) }.orEmpty()
                code to (runCatching { JSONObject(text.ifBlank { "{}" }) }.getOrDefault(JSONObject()))
            } finally {
                c.disconnect()
            }
        }

    /**
     * The one-tap path: finds or creates the private repo "<you>-Konula" and makes sure the app can use it.
     * Returns null when it can't (no installation yet, or GitHub refused), so the caller falls back to picking.
     */
    suspend fun ensureDriveRepo(token: String): Repo? {
        val login = json("GET", "https://api.github.com/user", token).second.optString("login").ifBlank { return null }
        val name = "$login-Konula"
        val all = repos(token)
        // Respect what the user picked on GitHub: their own "<you>-Konula", or the one repository they allowed.
        all.firstOrNull { it.name.equals(name, ignoreCase = true) && it.owner.equals(login, ignoreCase = true) }?.let { return it }
        if (all.size == 1) return all[0]
        val installs = json("GET", "https://api.github.com/user/installations", token).second.optJSONArray("installations") ?: return null
        if (installs.length() == 0) return null
        // Several repos allowed on purpose: let the user pick. "All repositories" (or none yet): create ours.
        val allRepos = (0 until installs.length()).any { installs.getJSONObject(it).optString("repository_selection") == "all" }
        if (all.size > 1 && !allRepos) return null
        val created = json(
            "POST", "https://api.github.com/user/repos", token,
            JSONObject().put("name", name).put("private", true).put("auto_init", true)
                .put("description", "My Konula cloud drive (private)"),
        )
        val repo = when (created.first) {
            201 -> created.second
            422 -> json("GET", "https://api.github.com/repos/$login/$name", token).let { if (it.first == 200) it.second else return null }
            else -> return null
        }
        // An installation limited to chosen repositories has to be told about the new one.
        val id = installs.getJSONObject(0).getLong("id")
        if (installs.getJSONObject(0).optString("repository_selection") == "selected") {
            json("PUT", "https://api.github.com/user/installations/$id/repositories/${repo.getLong("id")}", token)
        }
        return Repo(login, repo.getString("name"), repo.optBoolean("private", true), repo.optString("default_branch", "main"))
    }

    suspend fun start(clientId: String): DeviceCode {
        val j = request("POST", "https://github.com/login/device/code", mapOf("client_id" to clientId))
        if (!j.has("device_code")) error(j.optString("error_description", "Could not start GitHub login"))
        return DeviceCode(
            j.getString("device_code"), j.getString("user_code"), j.getString("verification_uri"),
            j.optInt("interval", 5), j.optInt("expires_in", 900),
        )
    }

    /** Polls until the user approves; returns the access token. Cancelling the coroutine stops it. */
    suspend fun poll(clientId: String, dc: DeviceCode): String {
        var interval = dc.interval
        val deadline = System.currentTimeMillis() + dc.expiresIn * 1000L
        while (System.currentTimeMillis() < deadline) {
            delay(interval * 1000L)
            // A flaky network (DNS hiccup, Wi-Fi to mobile switch while the user is in the browser) must not
            // end the login: keep asking until the code expires.
            val j = try {
                request(
                    "POST", "https://github.com/login/oauth/access_token",
                    mapOf(
                        "client_id" to clientId,
                        "device_code" to dc.deviceCode,
                        "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
                    ),
                )
            } catch (e: java.io.IOException) {
                continue
            }
            when (val err = j.optString("error")) {
                "" -> return j.getString("access_token")
                "authorization_pending" -> {}
                "slow_down" -> interval = j.optInt("interval", interval + 5)
                "access_denied" -> error("Login was denied")
                "expired_token" -> error("Code expired, please try again")
                else -> error(j.optString("error_description", err))
            }
        }
        error("Code expired, please try again")
    }

    /** Repositories the GitHub App is installed on (this is how the user picks one repo). */
    suspend fun repos(token: String): List<Repo> {
        val installs = request("GET", "https://api.github.com/user/installations", token = token)
            .optJSONArray("installations") ?: return emptyList()
        val out = mutableListOf<Repo>()
        for (i in 0 until installs.length()) {
            val id = installs.getJSONObject(i).getLong("id")
            val arr = request("GET", "https://api.github.com/user/installations/$id/repositories?per_page=100", token = token)
                .optJSONArray("repositories") ?: continue
            for (k in 0 until arr.length()) {
                val r = arr.getJSONObject(k)
                out += Repo(
                    r.getJSONObject("owner").getString("login"), r.getString("name"),
                    r.optBoolean("private"), r.optString("default_branch", "main"),
                )
            }
        }
        return out
    }
}
