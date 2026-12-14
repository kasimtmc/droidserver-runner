package com.plyg.droidserver.runner.container

import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Katman açmanın güvenliği gerçek Android dosya sisteminde (android.system.Os JVM'de yok): kötü niyetli bir katman
 * kök dizinin dışına (Runner'ın kendi dosyalarına) yazamamalı ve oradan silememeli.
 */
@RunWith(AndroidJUnit4::class)
class LayersTest {
    private lateinit var dir: File
    private lateinit var root: File
    private lateinit var outside: File

    @Before
    fun setUp() {
        dir = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "layers-test").apply { Layers.deleteTree(this); mkdirs() }
        root = File(dir, "rootfs").apply { mkdirs() }
        outside = File(dir, "outside").apply { mkdirs() }
        File(outside, "keep.txt").writeText("dokunulmamalı")
    }

    @After
    fun tearDown() = Layers.deleteTree(dir)

    @Test
    fun siradanKatman() {
        apply(
            Entry("etc/", '5'),
            Entry("etc/hostname", '0', "box"),
            Entry("bin/sh", '2', link = "/bin/busybox"),
            Entry("bin/busybox", '0', "elf", mode = "4755".toInt(8)),
            Entry("etc/hostname2", '1', link = "etc/hostname"),
        )
        assertEquals("box", File(root, "etc/hostname").readText())
        assertEquals("/bin/busybox", Os.readlink(File(root, "bin/sh").path))
        assertEquals("box", File(root, "etc/hostname2").readText())
        assertEquals("setuid atılır", 0, Os.lstat(File(root, "bin/busybox").path).st_mode and "4000".toInt(8))
    }

    @Test
    fun ustDizinleKokDisinaYazilamaz() {
        apply(Entry("../outside/evil.txt", '0', "x"), Entry("a/../../outside/evil2.txt", '0', "x"))
        assertFalse(File(outside, "evil.txt").exists())
        assertFalse(File(outside, "evil2.txt").exists())
        // `..` kökte durur: dosya kök dizinin içine düşer.
        assertTrue(File(root, "outside/evil.txt").exists())
    }

    @Test
    fun sembolikBagUzerindenKokDisinaYazilamaz() {
        // Mutlak bağ kök dizine göre çözülür; göreli bağın `..`'ları kökte durur.
        apply(
            Entry("abs", '2', link = outside.absolutePath),
            Entry("abs/evil.txt", '0', "x"),
            Entry("rel", '2', link = "../../../outside"),
            Entry("rel/evil2.txt", '0', "x"),
        )
        assertEquals(listOf("keep.txt"), outside.list()!!.sorted())
    }

    @Test
    fun bagin_yerine_yazmak_bagi_degistirir_hedefi_degil() {
        apply(Entry("link", '2', link = File(outside, "keep.txt").absolutePath))
        // Aynı adlı bir dosya bağın kendisinin yerine geçer; dışarıdaki hedefe yazılmaz.
        apply(Entry("link", '0', "yeni"))
        assertEquals("dokunulmamalı", File(outside, "keep.txt").readText())
        assertEquals("yeni", File(root, "link").readText())
    }

    @Test
    fun silmeIsaretiKokDisindakiniSilemez() {
        apply(
            Entry("abs", '2', link = outside.absolutePath),
            Entry("abs/.wh.keep.txt", '0'),
            Entry("abs/.wh..wh..opq", '0'),
            Entry(".wh..", '0'),
            Entry("x/.wh...", '0'),
        )
        assertTrue(File(outside, "keep.txt").exists())
        assertTrue(root.exists())
    }

    @Test
    fun silmeIsaretleri() {
        apply(Entry("d/a", '0', "1"), Entry("d/b", '0', "2"), Entry("e/c", '0', "3"))
        apply(Entry("d/.wh.a", '0'), Entry("e/.wh..wh..opq", '0'), Entry("e/new", '0', "4"))
        assertEquals(listOf("b"), File(root, "d").list()!!.toList())
        assertEquals(listOf("new"), File(root, "e").list()!!.toList())
    }

    @Test
    fun sabitBagKaynagiKokDisindaOlamaz() {
        apply(Entry("hl", '1', link = "../outside/keep.txt"), Entry("hl2", '1', link = File(outside, "keep.txt").absolutePath))
        // Kaynak kök dizinde aranır; dışarıdaki dosya kopyalanmaz ya da bağlanmaz.
        assertFalse(File(root, "hl").exists())
        assertFalse(File(root, "hl2").exists())
    }

    @Test
    fun silmeBaglariIzlemez() {
        Os.symlink(outside.absolutePath, File(root, "out").path)
        Layers.deleteTree(root)
        assertTrue(File(outside, "keep.txt").exists())
    }

    private data class Entry(val name: String, val type: Char, val data: String = "", val link: String = "", val mode: Int = "644".toInt(8))

    private fun apply(vararg entries: Entry) = Layers(root).apply(ByteArrayInputStream(tar(entries.toList())))

    /** En küçük ustar arşivi. */
    private fun tar(entries: List<Entry>): ByteArray {
        val out = ByteArrayOutputStream()
        for (e in entries) {
            val body = e.data.toByteArray()
            val h = ByteArray(512)
            fun put(off: Int, s: String) = s.toByteArray().copyInto(h, off)
            fun octal(off: Int, len: Int, v: Long) = put(off, v.toString(8).padStart(len - 1, '0'))
            put(0, e.name)
            octal(100, 8, e.mode.toLong())
            octal(108, 8, 0); octal(116, 8, 0)
            octal(124, 12, if (e.type == '0') body.size.toLong() else 0)
            octal(136, 12, 0)
            h[156] = e.type.code.toByte()
            put(157, e.link)
            put(257, "ustar\u0000"); put(263, "00")
            for (i in 148 until 156) h[i] = ' '.code.toByte()
            octal(148, 7, h.sumOf { it.toInt() and 0xff }.toLong())
            out.write(h)
            if (e.type == '0' && body.isNotEmpty()) {
                out.write(body)
                out.write(ByteArray((512 - body.size % 512) % 512))
            }
        }
        out.write(ByteArray(1024))
        return out.toByteArray()
    }
}
