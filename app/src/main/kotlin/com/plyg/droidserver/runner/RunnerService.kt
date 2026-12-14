package com.plyg.droidserver.runner

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder

/** DroidServer'ın bağlandığı servis. Her çağrıda arayanın imzası denetlenir; farklı imzalı uygulama SecurityException alır. */
class RunnerService : Service() {
    private val binder = object : IRunner.Stub() {
        override fun hello(clientProtocol: Int): String {
            verify()
            return Runner.info(this@RunnerService).toString()
        }

        override fun sendSms(to: String, text: String): String {
            verify()
            return Runner.sendSms(this@RunnerService, to, text)
        }
    }

    private fun verify() {
        val uid = Binder.getCallingUid()
        if (!Runner.trusted(this, uid)) throw SecurityException(getString(R.string.err_untrusted, packageManager.getNameForUid(uid) ?: uid.toString()))
    }

    override fun onBind(intent: Intent): IBinder = binder
}
