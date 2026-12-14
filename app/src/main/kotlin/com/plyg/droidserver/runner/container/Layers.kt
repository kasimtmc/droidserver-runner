package com.plyg.droidserver.runner.container

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * İmaj katmanlarını kök dizine açar (OCI kuralları: sırayla, `.wh.` silme işaretleri, `.wh..wh..opq` klasör
 * temizleme).
 *
 * Güvenlik: tüm yollar kök dizin içinde, sembolik bağlar chroot'taki gibi (mutlak hedef = kök dizin) çözülerek
 * kurulur; kötü niyetli bir katman bağ üzerinden kök dizin dışına (Runner'ın kendi dosyalarına) yazamaz ve silemez.
 * Sahiplik yok sayılır (proot sahte root verir); setuid bitleri atılır, aygıt dosyaları atlanır.
 */
class Layers(private val root: File) {
    private val rootPath = root.absolutePath

    fun apply(tar: InputStream) {
        val reader = TarReader(tar)
        while (true) {
            val e = reader.next() ?: break
            val parts = components(e.name)
            if (parts.isEmpty()) continue
            val base = parts.last()
            if (base == ".." || base.removePrefix(".wh.").let { it.isEmpty() || it == "." || it == ".." }) continue
            val parent = resolve(parts.dropLast(1), followLast = true)
            when {
                base == ".wh..wh..opq" -> if (isDirectory(parent)) parent.listFiles()?.forEach(::deleteTree)
                base.startsWith(".wh.") -> deleteTree(File(parent, base.removePrefix(".wh.")))
                else -> extract(reader, e, parent, base)
            }
        }
    }

    private fun extract(reader: TarReader, e: TarReader.Entry, parent: File, base: String) {
        ensureDir(parent)
        val target = File(parent, base)
        when (e.type) {
            '5' -> {
                if (exists(target) && !isDirectory(target)) deleteTree(target)
                if (!exists(target) && !target.mkdir()) throw IOException("klasör oluşturulamadı: ${e.name}")
                chmod(target, (e.mode and 0x1ff) or 0x1c0)
            }
            '0', '7' -> {
                if (exists(target)) deleteTree(target)
                target.outputStream().use { out -> reader.content().copyTo(out, 64 * 1024) }
                chmod(target, (e.mode and 0x1ff) or 0x180)
            }
            '2' -> {
                if (exists(target)) deleteTree(target)
                Os.symlink(e.linkName, target.path)
            }
            '1' -> {
                if (exists(target)) deleteTree(target)
                val source = resolve(components(e.linkName), followLast = false)
                if (!exists(source) || isDirectory(source) || isSymlink(source)) {
                    if (isSymlink(source)) Os.symlink(Os.readlink(source.path), target.path)
                    return
                }
                // Android uygulama klasöründe sabit bağ (link) çoğunlukla yasak: kopyalanır.
                try {
                    Os.link(source.path, target.path)
                } catch (_: ErrnoException) {
                    source.inputStream().use { input -> target.outputStream().use { input.copyTo(it) } }
                    chmod(target, Os.lstat(source.path).st_mode and 0x1ff)
                }
            }
            else -> Unit // aygıt, FIFO: atlanır
        }
    }

    /** Kök dizine göre yol bileşenleri (`.` ve boşlar atılır; `..` çözümlemede ele alınır). */
    private fun components(path: String): List<String> = path.split('/').filter { it.isNotEmpty() && it != "." }

    /**
     * Bileşenleri kök dizin içinde çözer: `..` kökün üstüne çıkamaz, sembolik bağlar (son bileşen [followLast] ise o da)
     * kök dizine göre izlenir. Dönen yol her zaman kök dizinin içindedir.
     */
    fun resolve(parts: List<String>, followLast: Boolean): File {
        val stack = ArrayList<String>()
        val queue = ArrayDeque(parts)
        var hops = 0
        while (queue.isNotEmpty()) {
            val c = queue.removeFirst()
            if (c == "..") { if (stack.isNotEmpty()) stack.removeAt(stack.size - 1); continue }
            val candidate = File(rootPath, (stack + c).joinToString("/"))
            val last = queue.isEmpty()
            if ((!last || followLast) && isSymlink(candidate)) {
                if (++hops > 40) throw IOException("çok fazla sembolik bağ: ${parts.joinToString("/")}")
                val target = Os.readlink(candidate.path)
                if (target.startsWith("/")) stack.clear()
                components(target).asReversed().forEach(queue::addFirst)
                continue
            }
            stack += c
        }
        val f = if (stack.isEmpty()) File(rootPath) else File(rootPath, stack.joinToString("/"))
        check(f.path == rootPath || f.path.startsWith("$rootPath/")) { "kök dışı yol" }
        return f
    }

    /** Klasör yoksa üst klasörleriyle oluşturur (bağları izlemeden; [resolve] zaten çözdü). */
    private fun ensureDir(dir: File) {
        if (isDirectory(dir)) return
        if (exists(dir)) deleteTree(dir)
        dir.parentFile?.takeIf { it.path.length >= rootPath.length }?.let(::ensureDir)
        if (!dir.mkdir() && !isDirectory(dir)) throw IOException("klasör oluşturulamadı: $dir")
        chmod(dir, 0x1ed)
    }

    private fun chmod(f: File, mode: Int) = runCatching { Os.chmod(f.path, mode) }

    companion object {
        private fun lstat(f: File) = try { Os.lstat(f.path) } catch (_: ErrnoException) { null }

        fun exists(f: File) = lstat(f) != null
        fun isSymlink(f: File) = lstat(f)?.let { OsConstants.S_ISLNK(it.st_mode) } == true
        fun isDirectory(f: File) = lstat(f)?.let { OsConstants.S_ISDIR(it.st_mode) } == true

        /** Sembolik bağları izlemeden siler (bağın kendisi silinir, hedefi değil). */
        fun deleteTree(f: File) {
            val st = lstat(f) ?: return
            if (OsConstants.S_ISDIR(st.st_mode)) {
                runCatching { Os.chmod(f.path, 0x1c0) }
                (f.list() ?: emptyArray()).forEach { deleteTree(File(f, it)) }
            }
            try {
                Os.remove(f.path)
            } catch (e: ErrnoException) {
                throw IOException("silinemedi: $f (${e.message})")
            }
        }
    }
}
