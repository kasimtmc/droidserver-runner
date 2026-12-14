package com.plyg.droidserver.runner.container

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

/**
 * OCI / Docker Registry v2 istemcisi (anonim): manifest (çok platformluysa linux/arm64 seçilir), yapılandırma ve
 * katmanlar. Her blob sha256'yla doğrulanır.
 */
class Registry(private val ref: ImageRef, private val userAgent: String) {
    private var token: String? = null

    class Manifest(val digest: String, val config: Blob, val layers: List<Blob>)

    class Blob(val digest: String, val size: Long, val mediaType: String)

    /** Etiketin işaret ettiği arm64 manifestini getirir. */
    fun manifest(): Manifest {
        var (json, digest) = fetchManifest(ref.reference)
        if (json.has("manifests")) {
            val list = json.getJSONArray("manifests")
            val pick = (0 until list.length()).map { list.getJSONObject(it) }.firstOrNull { m ->
                val p = m.optJSONObject("platform") ?: return@firstOrNull false
                p.optString("os") == "linux" && p.optString("architecture") == "arm64" &&
                    p.optString("variant", "v8").let { it == "v8" || it.isEmpty() }
            } ?: throw IOException("$ref için arm64 (linux) sürümü yok; bu imaj telefonda çalışmaz")
            val r = fetchManifest(pick.getString("digest"))
            json = r.first
            digest = r.second
        }
        if (json.optInt("schemaVersion") != 2 || !json.has("config")) throw IOException("desteklenmeyen manifest: ${json.optString("mediaType")}")
        fun blob(o: JSONObject) = Blob(o.getString("digest"), o.optLong("size", -1), o.optString("mediaType"))
        val layers = json.getJSONArray("layers").let { a -> (0 until a.length()).map { blob(a.getJSONObject(it)) } }
        return Manifest(digest, blob(json.getJSONObject("config")), layers)
    }

    /** Blob'u [target]'a indirir ve özetini doğrular; [progress] indirilen bayt sayısıyla çağrılır. */
    fun download(blob: Blob, target: File, progress: (Long) -> Unit = {}) {
        val part = File(target.path + ".part")
        val md = MessageDigest.getInstance("SHA-256")
        open("/v2/${ref.repository}/blobs/${blob.digest}", accept = null).use { input ->
            part.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                var total = 0L
                var lastReport = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    md.update(buf, 0, n)
                    total += n
                    if (total - lastReport > 1_000_000) { progress(total); lastReport = total }
                }
                progress(total)
            }
        }
        val actual = "sha256:" + md.digest().joinToString("") { "%02x".format(it) }
        if (actual != blob.digest) {
            part.delete()
            throw IOException("özet uyuşmuyor: ${blob.digest}")
        }
        if (!part.renameTo(target)) throw IOException("yazılamadı: $target")
    }

    private fun fetchManifest(reference: String): Pair<JSONObject, String> {
        val bytes = open("/v2/${ref.repository}/manifests/$reference", MANIFEST_TYPES).use { it.readBytes() }
        val digest = "sha256:" + MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        if (reference.startsWith("sha256:") && reference != digest) throw IOException("manifest özeti uyuşmuyor: $reference")
        return JSONObject(String(bytes)) to digest
    }

    /** İsteği açar; 401'de anonim belirteç alıp yeniden dener, yönlendirmeleri belirteç göndermeden izler. */
    private fun open(path: String, accept: String?): InputStream {
        var url = URL(ref.baseUrl + path)
        var auth = true
        var tried = false
        repeat(MAX_REDIRECTS) {
            val c = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 20_000
                readTimeout = 60_000
                setRequestProperty("User-Agent", userAgent)
                accept?.let { setRequestProperty("Accept", it) }
                if (auth) token?.let { setRequestProperty("Authorization", "Bearer $it") }
            }
            when (val code = c.responseCode) {
                200 -> return c.inputStream
                401 -> {
                    val header = c.getHeaderField("WWW-Authenticate")
                    c.disconnect()
                    if (tried || header == null || !auth) throw IOException("$ref: erişim reddedildi (özel imajlar desteklenmiyor)")
                    tried = true
                    token = fetchToken(header)
                }
                301, 302, 303, 307, 308 -> {
                    val location = c.getHeaderField("Location") ?: throw IOException("yönlendirme adresi yok")
                    c.disconnect()
                    val next = URI(url.toString()).resolve(location).toURL()
                    if (next.host != url.host) auth = false
                    if (url.protocol == "https" && next.protocol != "https") throw IOException("güvensiz yönlendirme")
                    url = next
                }
                404 -> { c.disconnect(); throw IOException("$ref bulunamadı") }
                429 -> { c.disconnect(); throw IOException("kayıt defteri istek sınırı aşıldı (429); biraz sonra yeniden deneyin") }
                else -> { c.disconnect(); throw IOException("$ref: HTTP $code") }
            }
        }
        throw IOException("çok fazla yönlendirme")
    }

    private fun fetchToken(header: String): String {
        val params = Regex("""(\w+)="([^"]*)"""").findAll(header).associate { it.groupValues[1] to it.groupValues[2] }
        val realm = params["realm"] ?: throw IOException("belirteç adresi yok")
        if (!header.trim().startsWith("Bearer", ignoreCase = true) || !realm.startsWith("https://")) throw IOException("desteklenmeyen kimlik doğrulama")
        val query = listOfNotNull(
            params["service"]?.let { "service=" + URLEncoder.encode(it, "UTF-8") },
            (params["scope"] ?: "repository:${ref.repository}:pull").let { "scope=" + URLEncoder.encode(it, "UTF-8") },
        ).joinToString("&")
        val c = (URL("$realm?$query").openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 30_000
            setRequestProperty("User-Agent", userAgent)
        }
        if (c.responseCode != 200) throw IOException("belirteç alınamadı: HTTP ${c.responseCode}")
        val json = JSONObject(c.inputStream.use { String(it.readBytes()) })
        return json.optString("token").ifEmpty { json.optString("access_token") }.ifEmpty { throw IOException("belirteç boş") }
    }

    companion object {
        private const val MAX_REDIRECTS = 8
        private const val MANIFEST_TYPES = "application/vnd.oci.image.index.v1+json, " +
            "application/vnd.docker.distribution.manifest.list.v2+json, " +
            "application/vnd.oci.image.manifest.v1+json, " +
            "application/vnd.docker.distribution.manifest.v2+json"
    }
}
