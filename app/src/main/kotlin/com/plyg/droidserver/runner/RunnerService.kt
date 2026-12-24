package com.plyg.droidserver.runner

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import com.plyg.droidserver.runner.container.Engine
import org.json.JSONObject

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

        override fun container(op: String, args: String, owner: IBinder?): String {
            verify()
            val uid = Binder.getCallingUid()
            return try {
                if (!Runner.containers(this@RunnerService)) throw IllegalStateException(getString(R.string.err_abi))
                val a = JSONObject(args.ifEmpty { "{}" })
                val engine = Engine.get(this@RunnerService)
                engine.touch(uid)
                when (op) {
                    "pull" -> engine.pull(a.getString("image"), a.optLong("after"))
                    "run" -> engine.run(a, owner, uid)
                    "shell" -> engine.run(a, owner, uid, shell = true)
                    "read" -> engine.read(a.getString("run"), a.optLong("after"))
                    "write" -> JSONObject().also { engine.write(a.getString("run"), a.getString("line")) }
                    "signal" -> JSONObject().also { engine.signal(a.getString("run"), a.optString("sig", "TERM")) }
                    "list" -> engine.list()
                    "removeImage" -> JSONObject().also { engine.removeImage(a.getString("image")) }
                    "removeData" -> JSONObject().also { engine.removeData(a.getString("app")) }
                    else -> throw IllegalArgumentException("op: $op")
                }.toString()
            } catch (e: Exception) {
                JSONObject().put("error", e.message ?: e.javaClass.simpleName).toString()
            }
        }
    }

    private fun verify() {
        val uid = Binder.getCallingUid()
        if (!Runner.trusted(this, uid)) throw SecurityException(getString(R.string.err_untrusted, packageManager.getNameForUid(uid) ?: uid.toString()))
    }

    override fun onCreate() {
        super.onCreate()
        Engine.get(this).onActiveChanged = { n -> ContainerService.update(applicationContext, n) }
    }

    override fun onBind(intent: Intent): IBinder = binder
}
