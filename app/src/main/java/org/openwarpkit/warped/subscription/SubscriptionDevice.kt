package org.openwarpkit.warped.subscription

import android.content.Context
import android.os.Build
import android.provider.Settings
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

internal class SubscriptionDevice(androidId: String, model: String) {
    private val hwid: String
    private val deviceModel = model.filter { it in ' '..'~' }.trim().take(128)

    init {
        val id = androidId.trim().lowercase()
        require(id.length in 1..16 && id.all { it in "0123456789abcdef" } && id.any { it != '0' })
        val input = "warped:hwid:v1:" + id.padStart(16, '0')
        hwid =
            MessageDigest.getInstance("SHA-256").digest(input.encodeToByteArray()).toHexString(0, 8)
    }

    fun applyTo(connection: HttpsURLConnection) {
        connection.setRequestProperty("x-hwid", hwid)
        connection.setRequestProperty("x-device-os", "Android")
        if (deviceModel.isNotEmpty()) connection.setRequestProperty("x-device-model", deviceModel)
    }
}

internal fun subscriptionDownloader(context: Context): suspend (URL) -> String {
    val resolver = context.applicationContext.contentResolver
    val device by lazy {
        val id = Settings.Secure.getString(resolver, Settings.Secure.ANDROID_ID)
        SubscriptionDevice(checkNotNull(id), Build.MODEL)
    }
    return { url -> downloadSubscription(url, device = { device }) }
}
