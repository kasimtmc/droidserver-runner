package com.plyg.droidserver.runner

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.telephony.SmsManager
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

/** Runner'ın işleri: arayan denetimi, el sıkışma bilgisi ve SMS gönderme. Sınırlar ve denetim kaydı DroidServer'dadır. */
object Runner {
    /** Protokol sürümü; IRunner.aidl'e yöntem eklendikçe artar. */
    const val PROTOCOL = 1

    /** DroidServer'ın paketleri (Play/GitHub ve debug). */
    val CLIENTS = listOf("com.plyg.droidserver", "com.plyg.droidserver.debug")

    /** Arayan uygulama Runner'la aynı anahtarla mı imzalanmış? */
    fun trusted(context: Context, uid: Int): Boolean =
        uid == Process.myUid() || context.packageManager.checkSignatures(uid, Process.myUid()) == PackageManager.SIGNATURE_MATCH

    fun smsPermission(context: Context) = context.checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

    fun telephony(context: Context) = context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)

    fun info(context: Context): JSONObject = JSONObject()
        .put("protocol", PROTOCOL)
        .put("version", BuildConfig.VERSION_NAME)
        .put("capabilities", JSONArray().put("sms"))
        .put("sms", JSONObject().put("permission", smsPermission(context)).put("telephony", telephony(context)))

    /** Boş dize: gönderildi; aksi hata iletisi (cihazın dilinde). */
    fun sendSms(context: Context, to: String, text: String): String {
        if (!telephony(context)) return context.getString(R.string.err_no_telephony)
        if (!smsPermission(context)) return context.getString(R.string.err_no_permission)
        if (to.isBlank() || text.isEmpty()) return context.getString(R.string.err_empty)
        val sms = (if (Build.VERSION.SDK_INT >= 31) context.getSystemService(SmsManager::class.java) else @Suppress("DEPRECATION") SmsManager.getDefault())
            ?: return context.getString(R.string.err_no_telephony)
        return try {
            val parts = sms.divideMessage(text)
            if (parts.size > 1) sms.sendMultipartTextMessage(to, null, parts, null, null) else sms.sendTextMessage(to, null, text, null, null)
            Stats.sent(context)
            ""
        } catch (e: RuntimeException) {
            (e.message ?: e.javaClass.simpleName).also { Stats.failed(context, it) }
        }
    }

    /** Ekranda gösterilen sayaçlar (yalnızca bu cihazda; numara ve metin saklanmaz). */
    object Stats {
        private fun prefs(c: Context) = c.getSharedPreferences("stats", Context.MODE_PRIVATE)
        fun sent(c: Context) = prefs(c).edit { putInt("sent", count(c) + 1).putLong("last", System.currentTimeMillis()).remove("error") }
        fun failed(c: Context, error: String) = prefs(c).edit { putString("error", error) }
        fun count(c: Context) = prefs(c).getInt("sent", 0)
        fun last(c: Context) = prefs(c).getLong("last", 0L)
        fun error(c: Context): String? = prefs(c).getString("error", null)
    }
}
