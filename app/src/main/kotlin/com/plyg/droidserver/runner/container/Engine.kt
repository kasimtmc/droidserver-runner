package com.plyg.droidserver.runner.container

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.os.IBinder
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import com.plyg.droidserver.runner.BuildConfig
import com.plyg.droidserver.runner.R
import com.plyg.droidserver.runner.Runner
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/**
 * Container motoru (Faz 26): imajları çeker, her uygulama için kök dizini hazırlar ve süreci PRoot altında çalıştırır.
 *
 * Yeniden başlatma, sağlık denetimi ve erişim DroidServer'dadır; Runner tek bir çalıştırmayı yürütür ve çıktısını,
 * girişini ve sinyallerini AIDL üzerinden taşır. Ağ: süreç yalnızca 127.0.0.1'de dinleyebilir (`--ds-net`), container
 * portları DroidServer'ın verdiği portlara eşlenir.
 */
class Engine private constructor(private val context: Context) {
    private val base = File(context.filesDir, "containers")
    private val blobs = File(base, "blobs/sha256")
    private val images = File(base, "images")
    private val roots = File(base, "roots")
    private val volumes = File(base, "volumes")
    private val tmp = File(context.cacheDir, "proot")
    private val libDir = File(context.applicationInfo.nativeLibraryDir)
    private val userAgent = "DroidServer-Runner/${BuildConfig.VERSION_NAME}"

    private val pulls = ConcurrentHashMap<String, Job>()
    private val runs = ConcurrentHashMap<String, Run>()

    /**
     * Uygulama (uid) başına son çağrı zamanı ([SystemClock.uptimeMillis]: telefonun uykusu sayılmaz). DroidServer
     * çalışan her container'ın çıktısını sürekli okur; [SILENCE_MS] boyunca hiç çağrı gelmezse o uygulamanın
     * container'ları durdurulur (37.1: DroidServer donduysa ya da container'ı unuttuysa). Ölmesi [run]'daki
     * `linkToDeath` ile ayrıca yakalanır.
     */
    private val lastContact = ConcurrentHashMap<Int, Long>()

    init {
        Thread({
            while (true) {
                Thread.sleep(WATCH_MS)
                runCatching { stopSilent() }
            }
        }, "runner-watchdog").apply { isDaemon = true }.start()
    }

    /** [uid]'den çağrı geldi. */
    fun touch(uid: Int) {
        lastContact[uid] = SystemClock.uptimeMillis()
    }

    private fun stopSilent() {
        val now = SystemClock.uptimeMillis()
        runs.values.filter { it.exitCode == null && now - (lastContact[it.uid] ?: 0L) > SILENCE_MS }.forEach { run ->
            run.log.add("DroidServer'dan ${SILENCE_MS / 1000} sn haber alınamadı; container durduruluyor")
            Thread({ stop(run, 10) }, "silent-${run.app}").start()
            lastContact[run.uid] = now // aynı container için her turda yeni durdurma başlatılmasın
        }
    }

    /** Çalışan container sayısı değişince (ön plan hizmeti için). */
    @Volatile
    var onActiveChanged: (Int) -> Unit = {}

    // ---------- Çıktı halkası ----------

    /** Satır günlüğü: sıra numaralı, en çok [MAX_LINES] satır. */
    class Log {
        private val lines = ArrayDeque<String>()
        private var first = 0L

        @Synchronized
        fun add(line: String) {
            lines.addLast(line.take(4000))
            if (lines.size > MAX_LINES) { lines.removeFirst(); first++ }
        }

        @Synchronized
        fun since(after: Long): Pair<List<String>, Long> {
            val from = maxOf(after, first)
            val list = lines.drop((from - first).toInt())
            return list to (first + lines.size)
        }
    }

    // ---------- İmaj çekme ----------

    inner class Job(val ref: ImageRef) {
        val log = Log()
        @Volatile var state = "running"
        @Volatile var error: String? = null

        fun json(after: Long): JSONObject {
            val (lines, next) = log.since(after)
            return JSONObject().put("image", ref.toString()).put("state", state).put("lines", JSONArray(lines)).put("next", next)
                .apply { error?.let { put("error", it) } }
                .apply { if (state == "done") put("info", imageInfo(ref)) }
        }
    }

    /** Çekmeyi başlatır (sürmekte olanı paylaşır) ve durumunu döner. */
    fun pull(image: String, after: Long): JSONObject {
        val ref = ImageRef.parse(image)
        val key = ref.toString()
        val current = pulls[key]
        if (current != null && (current.state == "running" || after > 0)) return current.json(after)
        val job = Job(ref)
        pulls[key] = job
        Thread({ runPull(job) }, "pull-$key").start()
        return job.json(0)
    }

    private fun runPull(job: Job) {
        val ref = job.ref
        try {
            job.log.add("$ref: manifest alınıyor")
            val registry = Registry(ref, userAgent)
            val manifest = try {
                registry.manifest()
            } catch (e: IOException) {
                if (metaFile(ref).isFile) {
                    job.log.add("kayıt defterine ulaşılamadı (${e.message}); telefondaki imaj kullanılıyor")
                    job.state = "done"
                    return
                }
                throw e
            }
            blobs.mkdirs()
            val config = blob(manifest.config.digest)
            if (!config.isFile) registry.download(manifest.config, config)
            val total = manifest.layers.size
            manifest.layers.forEachIndexed { i, layer ->
                if (layer.mediaType.contains("zstd")) throw IOException("zstd sıkıştırmalı katmanlar desteklenmiyor")
                val f = blob(layer.digest)
                if (f.isFile) {
                    job.log.add("katman ${i + 1}/$total hazır")
                } else {
                    val mb = if (layer.size > 0) " (%.1f MB)".format(layer.size / 1e6) else ""
                    job.log.add("katman ${i + 1}/$total indiriliyor$mb")
                    registry.download(layer, f)
                }
            }
            val cfg = JSONObject(config.readText()).optJSONObject("config") ?: JSONObject()
            val meta = JSONObject()
                .put("image", ref.toString())
                .put("manifest", manifest.digest)
                .put("config", manifest.config.digest)
                .put("layers", JSONArray(manifest.layers.map { JSONObject().put("digest", it.digest).put("mediaType", it.mediaType).put("size", it.size) }))
                .put("env", cfg.optJSONArray("Env") ?: JSONArray())
                .put("entrypoint", cfg.optJSONArray("Entrypoint") ?: JSONArray())
                .put("cmd", cfg.optJSONArray("Cmd") ?: JSONArray())
                .put("workdir", cfg.optString("WorkingDir"))
                .put("user", cfg.optString("User"))
                .put("ports", JSONArray(cfg.optJSONObject("ExposedPorts")?.keys()?.asSequence()?.toList().orEmpty()))
                .put("pulledAt", System.currentTimeMillis())
            images.mkdirs()
            writeAtomic(metaFile(ref), meta.toString())
            job.log.add("$ref hazır (${manifest.config.digest.take(19)})")
            job.state = "done"
        } catch (e: Exception) {
            job.error = e.message ?: e.javaClass.simpleName
            job.log.add("hata: ${job.error}")
            job.state = "failed"
        }
    }

    private fun blob(digest: String) = File(blobs, digest.removePrefix("sha256:"))
    private fun metaFile(ref: ImageRef) = File(images, ref.toString().replace(Regex("[^A-Za-z0-9._-]"), "_") + ".json")
    private fun meta(ref: ImageRef): JSONObject? = metaFile(ref).takeIf { it.isFile }?.let { JSONObject(it.readText()) }

    private fun imageInfo(ref: ImageRef): JSONObject? = meta(ref)?.let { m ->
        JSONObject().put("image", m.getString("image")).put("config", m.getString("config")).put("ports", m.optJSONArray("ports"))
            .put("size", m.getJSONArray("layers").let { a -> (0 until a.length()).sumOf { a.getJSONObject(it).optLong("size") } })
            .put("pulledAt", m.optLong("pulledAt"))
    }

    // ---------- Çalıştırma ----------

    inner class Run(val id: String, val app: String, val process: Process, val pid: Int, val uid: Int) {
        val log = Log()
        @Volatile var exitCode: Int? = null

        fun json(after: Long): JSONObject {
            val (lines, next) = log.since(after)
            return JSONObject().put("run", id).put("app", app).put("lines", JSONArray(lines)).put("next", next)
                .put("exited", exitCode != null).apply { exitCode?.let { put("code", it) } }
        }
    }

    /**
     * Container'ı başlatır. Aynı uygulamanın ([app]) çalışan bir kopyası varsa önce o durdurulur. [owner] ölürse
     * (DroidServer kapandı) container da durdurulur.
     *
     * [shell] (DroidServer 37.3, terminal): container'ın kök dizininde, aynı ortam ve birimlerle `/bin/sh` açılır; girdisi
     * satır satır ([write]), çıktısı [read] ile okunur (terminal yok: tam ekran programlar çalışmaz). Çalışan kopyaya
     * dokunulmaz, kök dizin yeniden kurulmaz; container yeniden başlarken kabuk da durdurulur.
     */
    fun run(args: JSONObject, owner: IBinder?, uid: Int, shell: Boolean = false): JSONObject {
        val app = args.getString("app")
        require(Regex("^[a-z0-9][a-z0-9:._-]{0,63}$").matches(app)) { "geçersiz uygulama kimliği" }
        val ref = ImageRef.parse(args.getString("image"))
        val m = meta(ref) ?: throw IOException("$ref çekilmemiş")
        if (!shell) runs.values.filter { it.app == app && it.exitCode == null }.forEach { stop(it, 10) }

        val key = app.replace(':', '_')
        val rootDir = File(roots, key)
        val rootfs = File(rootDir, "rootfs")
        val marker = File(rootDir, "image")
        val log = Log()
        if (shell && (!rootfs.isDirectory || !marker.isFile)) throw IOException("container hazır değil; önce uygulamayı başlatın")
        if (!shell && (!rootfs.isDirectory || marker.takeIf { it.isFile }?.readText() != m.getString("config"))) {
            log.add("kök dizin hazırlanıyor ($ref)")
            if (rootDir.exists()) Layers.deleteTree(rootDir)
            rootfs.mkdirs()
            val layers = m.getJSONArray("layers")
            val extractor = Layers(rootfs)
            for (i in 0 until layers.length()) {
                val l = layers.getJSONObject(i)
                val f = blob(l.getString("digest"))
                if (!f.isFile) throw IOException("katman eksik, imajı yeniden çekin: ${l.getString("digest").take(19)}")
                f.inputStream().buffered(256 * 1024).use { raw ->
                    val type = l.optString("mediaType")
                    val input = if (type.endsWith("gzip") || type.endsWith("+gzip") || type.contains("tar.gzip") || isGzip(f)) GZIPInputStream(raw, 64 * 1024) else raw
                    extractor.apply(input)
                }
            }
            marker.writeText(m.getString("config"))
        }
        writeNetworkFiles(rootfs, app)

        val user = args.optString("user").ifEmpty { m.optString("user") }
        val env = LinkedHashMap<String, String>()
        env["PATH"] = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
        env["HOME"] = "/root"
        m.optJSONArray("env")?.let { a -> for (i in 0 until a.length()) a.getString(i).split('=', limit = 2).takeIf { it.size == 2 }?.let { env[it[0]] = it[1] } }
        args.optJSONObject("env")?.let { e -> e.keys().forEach { env[it] = e.getString(it) } }
        env["HOSTNAME"] = key

        val entrypoint = m.optJSONArray("entrypoint").strings()
        val cmd = args.optJSONArray("cmd")?.strings()?.takeIf { it.isNotEmpty() } ?: m.optJSONArray("cmd").strings()
        // /bin/sh çoğunlukla busybox'a mutlak bağlantı: telefonda karşılığı yok, bağlantının kendisine bakılır.
        if (shell && runCatching { Os.lstat(File(rootfs, "bin/sh").path) }.isFailure) throw IOException("imajda /bin/sh yok; kabuk açılamaz")
        val argv = if (shell) listOf("/bin/sh") else entrypoint + cmd
        if (argv.isEmpty()) throw IOException("imajın başlatma komutu yok; komut verin")

        val command = mutableListOf(File(libDir, "libproot.so").path, "--kill-on-exit", "--ds-net", "--link2symlink", "--sysvipc", "-L")
        command += idOption(rootfs, user)
        command += listOf("-r", rootfs.path, "-b", "/dev", "-b", "/proc", "-b", "/sys", "-b", "/proc/self/fd:/dev/fd")
        args.optJSONArray("volumes")?.let { a ->
            for (i in 0 until a.length()) {
                val v = a.getJSONObject(i)
                val name = v.getString("name")
                require(Regex("^[a-z][a-z0-9-]{0,31}$").matches(name)) { "geçersiz birim adı: $name" }
                val mount = v.getString("mount")
                require(mount.startsWith("/") && ".." !in mount.split('/') && ':' !in mount) { "geçersiz bağlama yolu: $mount" }
                // DroidServer 33.1: "host" verilmişse telefondaki medya klasörü (salt okunur; izin yalnızca okumaya yeter).
                val host = v.optString("host").takeIf { it.isNotEmpty() }
                val dir = if (host == null) File(volumes, "$key/$name").apply { mkdirs() } else {
                    require((host.startsWith("/storage/") || host.startsWith("/sdcard/")) && ".." !in host.split('/') && ':' !in host) { "geçersiz medya klasörü: $host" }
                    if (!Runner.mediaPermission(context)) throw IOException(context.getString(R.string.err_no_media))
                    File(host).also { if (it.list() == null) throw IOException(context.getString(R.string.err_media_unreadable, host)) }
                }
                command += listOf("-b", "${dir.path}:$mount")
            }
        }
        command += listOf("-w", m.optString("workdir").ifEmpty { "/" })
        command += argv

        tmp.mkdirs()
        val pb = ProcessBuilder(command).redirectErrorStream(true)
        pb.environment().clear()
        pb.environment().putAll(env)
        pb.environment()["PROOT_LOADER"] = File(libDir, "libproot-loader.so").path
        pb.environment()["PROOT_LOADER_32"] = File(libDir, "libproot-loader32.so").path
        pb.environment()["PROOT_TMP_DIR"] = tmp.path
        if (!shell) args.optJSONArray("ports")?.let { a ->
            pb.environment()["DS_PORT_MAP"] = (0 until a.length()).joinToString(",") { a.getJSONObject(it).let { p -> "${p.getInt("container")}:${p.getInt("host")}" } }
        }
        // DroidServer 30.5: yerel döngüde bağlanılabilecek portlar (yoksa süzme yok: eski DroidServer).
        args.optJSONArray("allowPorts")?.let { a ->
            pb.environment()["DS_ALLOW_PORTS"] = (0 until a.length()).map { a.getInt(it) }.filter { it in 1..65535 }.joinToString(",")
        }
        log.add("başlatılıyor: ${argv.joinToString(" ")}")
        val process = pb.start()
        val run = Run(UUID.randomUUID().toString(), app, process, pidOf(process), uid)
        log.since(0).first.forEach(run.log::add)
        runs[run.id] = run
        owner?.let { b -> runCatching { b.linkToDeath({ stop(run, 10) }, 0) } }
        Thread({
            runCatching { process.inputStream.bufferedReader().forEachLine(run.log::add) }
            run.exitCode = runCatching { process.waitFor() }.getOrDefault(-1)
            run.log.add("çıktı, kod=${run.exitCode}")
            active()
            // Biten çalıştırmalar bir süre okunabilsin; sonra silinir.
            Thread.sleep(120_000)
            runs.remove(run.id)
        }, "run-$app").start()
        active()
        return JSONObject().put("run", run.id)
    }

    fun read(runId: String, after: Long): JSONObject = (runs[runId] ?: throw IOException("çalıştırma yok: $runId")).json(after)

    fun write(runId: String, line: String) {
        val run = runs[runId] ?: throw IOException("çalıştırma yok: $runId")
        require('\n' !in line && '\r' !in line) { "tek satır olmalı" }
        synchronized(run) { run.process.outputStream.run { write((line + "\n").toByteArray()); flush() } }
    }

    /** TERM: container'ın ana sürecine SIGTERM (temiz kapanış); KILL: PRoot'u ve tüm container süreçlerini öldürür ([kill]). */
    fun signal(runId: String, sig: String) {
        val run = runs[runId] ?: return
        when (sig) {
            "KILL" -> kill(run)
            else -> {
                val children = childrenOf(run.pid)
                if (children.isEmpty()) run.process.destroy()
                else children.forEach { runCatching { Os.kill(it, OsConstants.SIGTERM) } }
            }
        }
    }

    private fun stop(run: Run, graceSec: Long) {
        if (run.exitCode != null) return
        signal(run.id, "TERM")
        if (!run.process.waitFor(graceSec, TimeUnit.SECONDS)) kill(run)
    }

    /**
     * Zorla durdurma. Android'de `Process.destroyForcibly()` yalnızca `destroy()`'u, o da SIGTERM'i gönderir; PRoot buna
     * kapanmayabilir ve container çalışmaya devam eder. Ayrıca PRoot öldürülünce izlediği süreçler sahipsiz kalabilir:
     * önce PRoot'un bütün alt ağacı toplanır, sonra hepsine SIGKILL gönderilir.
     */
    private fun kill(run: Run) {
        if (run.exitCode != null || run.pid <= 0) return
        (descendantsOf(run.pid) + run.pid).forEach { runCatching { Os.kill(it, OsConstants.SIGKILL) } }
    }

    private fun descendantsOf(pid: Int): List<Int> = childrenOf(pid).filter { it != pid }.flatMap { listOf(it) + descendantsOf(it) }

    /** Uygulama silindi: kök dizini ve birimleri silinir. */
    fun removeData(app: String) {
        runs.values.filter { it.app == app }.forEach { stop(it, 5) }
        val key = app.replace(':', '_')
        File(roots, key).let { if (it.exists()) Layers.deleteTree(it) }
        File(volumes, key).let { if (it.exists()) Layers.deleteTree(it) }
    }

    /** İmajı ve başka imajın kullanmadığı katmanlarını siler. */
    fun removeImage(image: String) {
        val ref = ImageRef.parse(image)
        metaFile(ref).delete()
        val used = (images.listFiles() ?: emptyArray()).flatMap { f ->
            runCatching { JSONObject(f.readText()) }.getOrNull()?.let { m ->
                listOf(m.getString("config")) + m.getJSONArray("layers").let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("digest") } }
            }.orEmpty()
        }.map { it.removePrefix("sha256:") }.toSet()
        blobs.listFiles()?.filter { it.name !in used }?.forEach { it.delete() }
    }

    fun list(): JSONObject {
        val imgs = (images.listFiles() ?: emptyArray()).mapNotNull { f -> runCatching { JSONObject(f.readText()) }.getOrNull() }
            .mapNotNull { m -> imageInfo(ImageRef.parse(m.getString("image"))) }
        val active = runs.values.filter { it.exitCode == null }.map { JSONObject().put("run", it.id).put("app", it.app) }
        return JSONObject().put("images", JSONArray(imgs)).put("runs", JSONArray(active)).put("diskBytes", sizeOf(base))
    }

    fun activeCount(): Int = runs.values.count { it.exitCode == null }

    private fun active() = onActiveChanged(activeCount())

    // ---------- Yardımcılar ----------

    /** DNS: telefonun etkin ağındaki sunucular (yoksa genel çözümleyiciler); hosts: yerel adlar. */
    private fun writeNetworkFiles(rootfs: File, app: String) {
        val etc = File(rootfs, "etc")
        if (Layers.isSymlink(etc) || !Layers.isDirectory(etc)) { if (Layers.exists(etc)) Layers.deleteTree(etc); etc.mkdirs() }
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val dns = runCatching { cm.getLinkProperties(cm.activeNetwork)?.dnsServers.orEmpty().mapNotNull { it.hostAddress } }.getOrDefault(emptyList())
            .ifEmpty { listOf("1.1.1.1", "8.8.8.8") }
        for (name in listOf("resolv.conf", "hosts")) File(etc, name).let { if (Layers.isSymlink(it)) Layers.deleteTree(it) }
        File(etc, "resolv.conf").writeText(dns.joinToString("") { "nameserver ${it.substringBefore('%')}\n" })
        File(etc, "hosts").writeText("127.0.0.1 localhost ${app.replace(':', '_')}\n::1 localhost ip6-localhost ip6-loopback\n")
        File(rootfs, "tmp").let { if (!Layers.exists(it)) it.mkdirs(); runCatching { Os.chmod(it.path, 0x3ff) } }
    }

    /** Kullanıcı: imajdaki `User` (ad veya uid[:gid]); yoksa sahte root. */
    private fun idOption(rootfs: File, user: String): List<String> {
        if (user.isEmpty() || user == "root" || user == "0" || user == "0:0") return listOf("-0")
        val (u, g) = user.split(':', limit = 2).let { it[0] to it.getOrNull(1) }
        fun lookup(file: String, name: String): String? = runCatching {
            File(rootfs, file).takeIf { !Layers.isSymlink(it) }?.readLines()?.map { it.split(':') }?.firstOrNull { it.size > 2 && it[0] == name }
        }.getOrNull()?.let { it[2] }
        val passwd = if (u.all(Char::isDigit)) null else runCatching {
            File(rootfs, "etc/passwd").takeIf { !Layers.isSymlink(it) }?.readLines()?.map { it.split(':') }?.firstOrNull { it.size > 3 && it[0] == u }
        }.getOrNull()
        val uid = if (u.all(Char::isDigit)) u else passwd?.get(2) ?: throw IOException("imajdaki kullanıcı bulunamadı: $u")
        val gid = when {
            g == null -> passwd?.get(3) ?: uid
            g.all(Char::isDigit) -> g
            else -> lookup("etc/group", g) ?: throw IOException("imajdaki grup bulunamadı: $g")
        }
        return listOf("-i", "$uid:$gid")
    }

    private fun childrenOf(pid: Int): List<Int> = runCatching {
        File("/proc/$pid/task/$pid/children").readText().trim().split(' ').filter { it.isNotEmpty() }.map { it.toInt() }
    }.getOrNull()?.takeIf { it.isNotEmpty() } ?: (File("/proc").list() ?: emptyArray()).mapNotNull { it.toIntOrNull() }.filter { p ->
        runCatching { File("/proc/$p/stat").readText().substringAfterLast(')').trim().split(' ')[1].toInt() == pid }.getOrDefault(false)
    }

    private fun isGzip(f: File) = f.inputStream().use { it.read() == 0x1f && it.read() == 0x8b }

    private fun sizeOf(f: File): Long {
        val st = runCatching { Os.lstat(f.path) }.getOrNull() ?: return 0
        if (!OsConstants.S_ISDIR(st.st_mode)) return st.st_size
        return (f.list() ?: emptyArray()).sumOf { sizeOf(File(f, it)) }
    }

    private fun writeAtomic(f: File, text: String) {
        val t = File(f.path + ".tmp")
        t.writeText(text)
        if (!t.renameTo(f)) throw IOException("yazılamadı: $f")
    }

    private fun JSONArray?.strings(): List<String> = this?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()

    companion object {
        private const val MAX_LINES = 2000
        private const val SILENCE_MS = 60_000L
        private const val WATCH_MS = 15_000L

        // Yalnızca uygulama context'i tutulur (get()), sızıntı yok.
        @SuppressLint("StaticFieldLeak")
        @Volatile
        private var instance: Engine? = null

        fun get(context: Context): Engine = instance ?: synchronized(this) {
            instance ?: Engine(context.applicationContext).also { instance = it }
        }

        /** Process'in pid'i (Android'de Java 9 API'si yok; gizli alan ya da toString). */
        fun pidOf(p: Process): Int = runCatching { p.javaClass.getDeclaredField("pid").apply { isAccessible = true }.getInt(p) }
            .getOrElse { Regex("pid=(\\d+)").find(p.toString())?.groupValues?.get(1)?.toInt() ?: -1 }
    }
}
