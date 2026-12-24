package com.plyg.droidserver.runner

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.plyg.droidserver.runner.container.Engine
import org.json.JSONObject

/**
 * YALNIZCA debug derlemesi: motoru adb'den denemek için.
 * `adb shell am broadcast -n com.plyg.droidserver.runner/.DebugReceiver --es op pull --es args '{"image":"alpine"}'`
 * Çağıran adb kabuğu sayılır (uid 2000): 60 sn hiç çağrı gelmezse buradan başlatılan container'lar da durdurulur.
 */
class DebugReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val op = intent.getStringExtra("op") ?: return
        val args = JSONObject(intent.getStringExtra("args") ?: "{}")
        val pending = goAsync()
        Thread {
            val engine = Engine.get(context)
            engine.onActiveChanged = { n -> ContainerService.update(context.applicationContext, n) }
            engine.touch(SHELL_UID)
            val out = runCatching {
                when (op) {
                    "pull" -> engine.pull(args.getString("image"), args.optLong("after"))
                    "run" -> engine.run(args, null, SHELL_UID)
                    "shell" -> engine.run(args, null, SHELL_UID, shell = true)
                    "read" -> engine.read(args.getString("run"), args.optLong("after"))
                    "write" -> JSONObject().also { engine.write(args.getString("run"), args.getString("line")) }
                    "signal" -> JSONObject().also { engine.signal(args.getString("run"), args.optString("sig", "TERM")) }
                    "list" -> engine.list()
                    "removeImage" -> JSONObject().also { engine.removeImage(args.getString("image")) }
                    "removeData" -> JSONObject().also { engine.removeData(args.getString("app")) }
                    else -> JSONObject().put("error", "op")
                }
            }.getOrElse { JSONObject().put("error", it.toString()) }
            pending.resultData = out.toString()
            pending.finish()
        }.start()
    }

    private companion object {
        const val SHELL_UID = 2000
    }
}
