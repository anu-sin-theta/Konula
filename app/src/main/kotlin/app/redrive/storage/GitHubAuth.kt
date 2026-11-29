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
            val j = request(
                "POST", "https://github.com/login/oauth/access_token",
                mapOf(
                    "client_id" to clientId,
                    "device_code" to dc.deviceCode,
                    "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
                ),
            )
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
