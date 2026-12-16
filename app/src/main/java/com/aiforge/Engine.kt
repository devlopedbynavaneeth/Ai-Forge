package com.aiforge

import android.content.ContentValues
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.provider.MediaStore
import com.android.apksig.ApkSigner
import java.io.File
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate

data class Change(val kind: String, val target: String, val res: String = "", val value: String = "") {
    val title get() = when (kind) {
        "overlay" -> "Change $res"
        "add" -> "Add an app"
        "remove" -> "Remove ${target.substringAfterLast('/')}"
        else -> "New boot animation"
    }
}

class Engine(private val ctx: Context) {
    private val work = File(ctx.filesDir, "work").apply { mkdirs() }
    val image = File(work, "system.img")
    private var base = ""
    private val libs = ctx.applicationInfo.nativeLibraryDir
    private val aapt = "$libs/libaapt2.so"

    /** Runs a bundled binary as the app's own user. No root. */
    private fun run(tool: String, vararg args: String, ok: Int = 0): String {
        val bin = "$libs/lib$tool.so"
        check(File(bin).exists()) { "lib$tool.so is missing from this build." }
        val pb = ProcessBuilder(listOf(bin) + args).redirectErrorStream(true)
        pb.environment()["TMPDIR"] = ctx.cacheDir.path
        pb.environment()["DEBUGFS_PAGER"] = "__none__"
        val p = pb.start()
        val out = p.inputStream.bufferedReader().readText()
        val code = p.waitFor()
        check(code in 0..ok) { out.takeLast(500).ifBlank { "$tool failed ($code)" } }
        return out
    }

    private fun fsck(vararg extra: String) = run("e2fsck", "-fy", *extra, image.path, ok = 2)

    private fun dq(path: String): String {
        check('"' !in path && '\n' !in path) { "Unsupported file name: $path" }
        return "\"$path\""
    }

    /** Runs debugfs commands against the image. debugfs exits 0 even on errors, so callers verify. */
    private fun debugfs(commands: List<String>, write: Boolean = false): String {
        val script = File(work, "cmds.txt").apply { writeText(commands.joinToString("\n", postfix = "\n")) }
        val args = (if (write) listOf("-w") else emptyList()) + listOf("-f", script.path, image.path)
        return run("debugfs", *args.toTypedArray())
    }

    private data class Entry(val name: String, val isDir: Boolean, val size: Long)

    /** Lists many directories in one debugfs run. */
    private fun list(dirs: List<String>): Map<String, List<Entry>> {
        val result = dirs.associateWith { mutableListOf<Entry>() }
        var current = ""
        debugfs(dirs.map { "ls -p ${dq(it)}" }).lineSequence().forEach { line ->
            if (line.startsWith("debugfs: ls -p ")) current = line.substringAfter('"').substringBeforeLast('"')
            else if (line.startsWith("/")) {
                // /inode/mode/uid/gid/name/size/
                val f = line.split('/')
                if (f.size >= 7 && f[1] != "0" && f[5] != "." && f[5] != "..")
                    result[current]?.add(Entry(f[5], f[2].startsWith("04"), f[6].toLongOrNull() ?: 0))
            }
        }
        return result
    }

    private fun entry(path: String): Entry? {
        val parent = path.substringBeforeLast('/').ifEmpty { "/" }
        return list(listOf(parent))[parent]?.find { it.name == path.substringAfterLast('/') }
    }

    // Agent 1: Inspector
    fun inspect(): List<String> {
        base = ""
        val head = image.inputStream().use { s -> ByteArray(2048).also { s.read(it) } }
        check(head[1080] == 0x53.toByte() && head[1081] == 0xEF.toByte()) { "Use a raw ext4 image (not sparse or EROFS)." }
        java.io.RandomAccessFile(image, "rw").use { it.setLength(it.length() + 400L * 1024 * 1024) }
        fsck()
        run("resize2fs", image.path)
        fsck("-E", "unshare_blocks")
        val system = list(listOf("/system"))["/system"].orEmpty()
        base = if (system.any { it.name == "framework" }) "/system" else ""

        val apks = mutableListOf<String>()
        var level = listOf("app", "priv-app", "framework", "product", "system_ext").map { "$base/$it" }
        repeat(4) {
            if (level.isEmpty()) return@repeat
            val next = mutableListOf<String>()
            list(level).forEach { (dir, entries) ->
                entries.forEach {
                    val path = "$dir/${it.name}"
                    if (it.isDir) next.add(path) else if (it.name.endsWith(".apk")) apks.add(path)
                }
            }
            level = next
        }
        check(apks.isNotEmpty()) { "No apps found in this image." }
        return apks.sorted()
    }

    /** Copies an APK out of the image so aapt2 can read it. */
    private fun extract(path: String): File {
        val out = File(work, "extracted.apk").apply { delete() }
        debugfs(listOf("dump ${dq(path)} ${dq(out.path)}"))
        check(out.length() > 0) { "Could not read ${path.substringAfterLast('/')}." }
        return out
    }

    fun resources(apk: String): List<String> {
        check(File(aapt).exists()) { "Add libaapt2.so to jniLibs to change text, colors and images." }
        val text = run("aapt2", "dump", "resources", extract(apk).path)
        return Regex("resource 0x\\w+ (?:[\\w.]+:)?((?:string|color|drawable)/[\\w.]+)")
            .findAll(text).map { it.groupValues[1] }.distinct().sorted().toList()
    }

    private fun framework() = "$base/framework/framework-res.apk"

    // Agent 3: Coder
    private fun overlay(apk: String, list: List<Change>): File {
        val pkg = run("aapt2", "dump", "packagename", extract(apk).path).trim()
        val android = extract(framework()).copyTo(File(work, "framework-res.apk"), true)
        val name = "aiforge." + pkg.replace('.', '_')
        val d = File(work, name).apply { deleteRecursively(); mkdirs() }
        val res = File(d, "res")
        File(res, "values").mkdirs(); File(res, "drawable-nodpi").mkdirs()
        val values = StringBuilder()
        list.forEach {
            val (type, key) = it.res.split("/")
            if (type == "drawable") File(it.value).copyTo(File(res, "drawable-nodpi/$key.png"), true)
            else {
                var v = it.value.replace("&", "&amp;").replace("<", "&lt;")
                if (type == "string") v = v.replace("'", "\\'").replace("\"", "\\\"")
                values.append("<$type name=\"$key\">$v</$type>")
            }
        }
        File(res, "values/v.xml").writeText("<resources>$values</resources>")
        File(d, "AndroidManifest.xml").writeText(
            "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\" package=\"$name\">" +
            "<overlay android:targetPackage=\"$pkg\" android:isStatic=\"true\" android:priority=\"999\"/>" +
            "<application android:hasCode=\"false\"/></manifest>")
        val zip = File(d, "r.zip"); val raw = File(d, "raw.apk"); val out = File(d, "$name.apk")
        run("aapt2", "compile", "--dir", res.path, "-o", zip.path)
        run("aapt2", "link", "-o", raw.path, "-I", android.path, "--manifest", "${d.path}/AndroidManifest.xml",
            "--min-sdk-version", "29", "--target-sdk-version", "34", zip.path)
        sign(raw, out)
        return out
    }

    private fun sign(input: File, output: File) {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!store.containsAlias("aiforge")) KeyPairGenerator.getInstance("RSA", "AndroidKeyStore").apply {
            initialize(KeyGenParameterSpec.Builder("aiforge", KeyProperties.PURPOSE_SIGN)
                .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA512)
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1).build())
        }.generateKeyPair()
        val signer = ApkSigner.SignerConfig.Builder("aiforge", store.getKey("aiforge", null) as PrivateKey,
            listOf(store.getCertificate("aiforge") as X509Certificate)).build()
        ApkSigner.Builder(listOf(signer)).setInputApk(input).setOutputApk(output).setMinSdkVersion(29).build().sign()
    }

    // Agent 4: Patcher
    private fun put(src: String, dst: String) {
        // Create missing folders one level at a time.
        var dir = ""
        dst.substringBeforeLast('/').split('/').filter { it.isNotEmpty() }.forEach { part ->
            val next = "$dir/$part"
            val found = entry(next)
            if (found == null) {
                debugfs(listOf("cd ${dq(dir.ifEmpty { "/" })}", "mkdir ${dq(part)}"), write = true)
                secure(next, "040755")
            }
            dir = next
        }
        val name = dst.substringAfterLast('/')
        val commands = mutableListOf("cd ${dq(dir)}")
        if (entry(dst) != null) commands.add("rm ${dq(name)}")
        commands.add("write ${dq(src)} ${dq(name)}")
        debugfs(commands, write = true)
        check(entry(dst)?.size == File(src).length()) { "Could not write $name. The image may be full." }
        secure(dst, "0100644")
    }

    /** Owner, permissions and SELinux label, without which Android ignores or rejects the file. */
    private fun secure(path: String, mode: String) {
        val label = File(work, "label").apply { writeBytes("u:object_r:system_file:s0\u0000".toByteArray()) }
        debugfs(listOf(
            "set_inode_field ${dq(path)} mode $mode",
            "set_inode_field ${dq(path)} uid 0",
            "set_inode_field ${dq(path)} gid 0",
            "ea_set -f ${dq(label.path)} ${dq(path)} security.selinux"), write = true)
        check("system_file" in debugfs(listOf("ea_get ${dq(path)} security.selinux"))) { "Could not label $path." }
    }

    fun build(plan: List<Change>): String {
        plan.filter { it.kind == "overlay" }.groupBy { it.target }.forEach { (apk, list) ->
            val o = overlay(apk, list); put(o.path, "$base/product/overlay/${o.name}")
        }
        plan.forEachIndexed { i, c ->
            when (c.kind) {
                "add" -> put(c.value, "$base/product/app/AIForge$i/AIForge$i.apk")
                "remove" -> {
                    debugfs(listOf("rm ${dq(c.target)}"), write = true)
                    check(entry(c.target) == null) { "Could not remove ${c.target}." }
                }
                "boot" -> put(c.value, "$base/media/bootanimation.zip")
            }
        }
        fsck()
        return export()
    }

    private fun export(): String {
        val name = "patched_system_${System.currentTimeMillis()}.img"
        val values = ContentValues().apply { put(MediaStore.Downloads.DISPLAY_NAME, name) }
        val uri = checkNotNull(ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)) {
            "Could not create a file in Download."
        }
        checkNotNull(ctx.contentResolver.openOutputStream(uri)).use { out -> image.inputStream().use { it.copyTo(out) } }
        return "Saved to Download/$name"
    }
}
