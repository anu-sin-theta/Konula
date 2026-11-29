package app.redrive.smart

import app.redrive.storage.SecureStore

/** Smart-search settings: the model download consent and when the heavy indexing runs. */
object SmartPrefs {
    /** The user agreed to download the model (asked once in a popup). */
    fun consented(s: SecureStore) = s.get("smart_consent") == "1"
    fun setConsented(s: SecureStore) = s.put("smart_consent", "1")

    /** Model download may use mobile data (otherwise Wi-Fi only). */
    fun anyNetwork(s: SecureStore) = s.get("smart_any_network") == "1"
    fun setAnyNetwork(s: SecureStore, on: Boolean) = s.put("smart_any_network", if (on) "1" else "0")

    /** Nightly full indexing time, default 02:00. */
    fun hour(s: SecureStore) = s.get("smart_hour")?.toIntOrNull() ?: 2
    fun minute(s: SecureStore) = s.get("smart_minute")?.toIntOrNull() ?: 0
    fun setTime(s: SecureStore, h: Int, m: Int) { s.put("smart_hour", "$h"); s.put("smart_minute", "$m") }

    /** Nightly run waits for the charger (default on). */
    fun chargingOnly(s: SecureStore) = s.get("smart_charging") != "0"
    fun setChargingOnly(s: SecureStore, on: Boolean) = s.put("smart_charging", if (on) "1" else "0")
}
