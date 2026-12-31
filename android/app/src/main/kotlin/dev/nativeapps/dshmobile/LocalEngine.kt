package dev.nativeapps.dshmobile

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import org.json.JSONObject
import org.tukaani.xz.XZInputStream
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.URL
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

/** Installs the APK runtime and owns one local DSH server. Call from a worker thread. */
class LocalEngine(context: Context) {
    private val context = context.applicationContext
    private var running: Running? = null
    private var loginUrl: String? = null

    @Synchronized
    @Throws(Exception::class)
    fun start(report: (String, Int) -> Unit = { _, _ -> }): String {
        report("checking", 0)
        val previous = running
        if (previous != null) {
            val currentUrl = loginUrl
            if (currentUrl != null && previous.process.isAlive) {
                report("ready", 100)
                return currentUrl
            }
            stop()
            if (running != null) throw IOException("Previous local runtime is still stopping")
        }

        val manifest = manifest()
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val executable = File(nativeDir, "libproot.so")
        if (!executable.canExecute()) throw IOException("Local runtime native executable is missing")
        val root = synchronized(INSTALL_LOCK) { installRoot(manifest, report) }
        report("starting", 95)
        val tempBase = File(context.cacheDir, "dsh-proot")
        ensureDirectory(tempBase)
        val temp = createStage(tempBase)
        val pidFile = File(root, "tmp/dsh-web.pid")
        try {
            unlinkIfPresent(pidFile)
            val port = pickPort()
            val builder = launch(manifest.getJSONObject("launch"), nativeDir, root, temp, port)
            val active = Running(builder.start(), pidFile, temp, port)
            running = active
            active.process.outputStream.close()
            active.drain()
            val url = waitForLogin(active)
            loginUrl = url
            report("ready", 100)
            return url
        } catch (error: Exception) {
            if (running != null) stop() else removeTreeQuietly(temp)
            throw error
        }
    }

    @Synchronized
    fun stop(): Boolean {
        loginUrl = null
        val active = running ?: return true
        var interrupted = Thread.interrupted()
        try {
            if (active.process.isAlive) {
                val guest = guestIdentity(active.pidFile, active.host)
                if (guest != null) {
                    signal(guest, OsConstants.SIGTERM)
                    awaitExit(active.process, 3_000)
                }
            }
        } catch (_: InterruptedException) {
            interrupted = true
        } finally {
            if (active.process.isAlive) {
                signal(active.host, OsConstants.SIGQUIT)
                try {
                    if (!awaitExit(active.process, 2_000)) {
                        active.process.destroyForcibly()
                        awaitExit(active.process, 1_000)
                    }
                } catch (_: InterruptedException) {
                    interrupted = true
                    active.process.destroyForcibly()
                }
            }
            if (!active.process.isAlive) {
                running = null
                removeTreeQuietly(active.temp)
            }
            if (interrupted) Thread.currentThread().interrupt()
        }
        return running == null
    }

    private fun manifest(): JSONObject = context.assets.open(ASSETS + "manifest.json").use { input ->
        val manifest = JSONObject(readText(input, 64 * 1024))
        val abi = manifest.getString("abi")
        if (manifest.getInt("schema") != 1 || (abi != "arm64-v8a" && abi != "x86_64") ||
            abi !in Build.SUPPORTED_ABIS || manifest.getString("rootfs") != "rootfs-$abi.tar.xz" ||
            manifest.getString("rootfsFormat") != "tar.xz"
        ) {
            throw IOException("Unsupported local runtime manifest or device ABI")
        }
        manifest
    }

    private fun installRoot(manifest: JSONObject, report: (String, Int) -> Unit): File {
        val checksum = manifest.getString("rootfsSha256")
        if (!SHA256.matches(checksum)) throw IOException("Invalid local runtime archive checksum")
        val base = File(context.filesDir, "runtime")
        ensureDirectory(base)
        val root = File(base, "rootfs-$checksum")
        if (isDirectory(root)) return root
        val archiveName = manifest.getString("rootfs")
        val bundled = context.assets.list("runtime")?.contains(archiveName) == true
        val downloaded = if (bundled) null else {
            val size = manifest.getLong("rootfsBytes")
            RuntimeDownload.obtain(RUNTIME_URL, size, checksum, File(base, "downloads")) { count ->
                report("downloading", (count * 69 / size).toInt())
            }
        }
        report("extracting", 70)
        base.listFiles { _, name -> name.startsWith("stage-") }?.forEach(::removeTreeQuietly)
        val stage = createStage(base)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            (downloaded?.inputStream() ?: context.assets.open(ASSETS + archiveName)).use { asset ->
                DigestInputStream(BufferedInputStream(asset, BUFFER_SIZE), digest).use { compressed ->
                    XZInputStream(compressed, 96 * 1024).use { decoded ->
                        TarArchiveInputStream(decoded, "UTF-8").use { tar ->
                            val buffer = ByteArray(BUFFER_SIZE)
                            extract(tar, stage, manifest, buffer) { report("extracting", it) }
                            // The tar reader stops at EOF records. Drain XZ to verify its footer and digest.
                            while (decoded.read(buffer) != -1) checkInterrupted()
                        }
                    }
                }
            }
            if (checksum != hex(digest.digest())) throw IOException("Local runtime archive checksum mismatch")
            Os.rename(stage.path, root.path)
            downloaded?.delete()
            return root
        } finally {
            removeTreeQuietly(stage)
        }
    }

    private fun launch(launch: JSONObject, nativeDir: File, root: File, temp: File, port: Int): ProcessBuilder {
        val values = linkedMapOf(
            "{NATIVE_LIB_DIR}" to nativeDir.absolutePath,
            "{ROOTFS}" to root.absolutePath,
            "{TMP}" to temp.absolutePath,
            "{FILES_DIR}" to context.filesDir.absolutePath,
            "{PORT}" to port.toString(),
        )
        val template = launch.getJSONArray("argv")
        val args = ArrayList<String>()
        for (i in 0 until template.length()) {
            val arg = template.getString(i)
            if (arg != "{GUEST_ENV}") args.add(expand(arg, values))
        }
        if (args.firstOrNull() != File(nativeDir, "libproot.so").path) {
            throw IOException("Invalid local runtime launch executable")
        }

        // Android does not expose Process.pid(). exec retains the shell PID without interpolating argv.
        val command = arrayListOf(
            "/system/bin/sh",
            "-c",
            "printf '${HOST_PID_PREFIX}%s\n' \"\$\$\"; exec \"\$@\"",
            "nsh-runtime",
        )
        command.addAll(args)
        val builder = ProcessBuilder(command).directory(context.filesDir)
        val env = builder.environment()
        env.clear()
        env["PATH"] = "/system/bin:/system/xbin"
        env["HOME"] = context.filesDir.absolutePath
        env["TMPDIR"] = temp.absolutePath
        env["ANDROID_ROOT"] = "/system"
        env["ANDROID_DATA"] = "/data"
        val declaredEnv = launch.getJSONObject("env")
        for (key in declaredEnv.keys()) env[key] = expand(declaredEnv.getString(key), values)
        return builder
    }

    private class Running(val process: Process, val pidFile: File, val temp: File, val port: Int) {
        @Volatile var host: ProcessIdentity? = null
        @Volatile var candidate: String? = null
        @Volatile var stdoutClosed = false

        fun drain() {
            val stdout = Thread({
                try {
                    BufferedInputStream(process.inputStream).use { input ->
                        val line = ByteArrayOutputStream()
                        var overflow = false
                        while (true) {
                            val value = input.read()
                            if (value == -1) break
                            if (value == '\n'.code) {
                                if (!overflow) observe(line.toByteArray().toString(Charsets.UTF_8))
                                overflow = false
                                line.reset()
                            } else if (line.size() < MAX_OUTPUT_LINE) {
                                line.write(value)
                            } else {
                                overflow = true
                            }
                        }
                        if (!overflow && line.size() != 0) observe(line.toByteArray().toString(Charsets.UTF_8))
                    }
                } catch (_: IOException) {
                    // The startup caller reports a bounded, secret-free error.
                } finally {
                    stdoutClosed = true
                }
            }, "nsh-dsh-stdout")
            stdout.isDaemon = true
            stdout.start()
            val stderr = Thread({
                try {
                    process.errorStream.use { input ->
                        val buffer = ByteArray(8192)
                        while (input.read(buffer) != -1) {
                            // Discard arbitrary guest output, which may contain credentials.
                        }
                    }
                } catch (_: IOException) {
                    // The process is closing its pipe.
                }
            }, "nsh-dsh-stderr")
            stderr.isDaemon = true
            stderr.start()
        }

        private fun observe(output: String) {
            val line = output.removeSuffix("\r")
            if (host == null && line.startsWith(HOST_PID_PREFIX)) {
                val seen = identity(parsePid(line.substring(HOST_PID_PREFIX.length)))
                if (seen != null && seen.parent == android.os.Process.myPid()) host = seen
            }
            if (candidate == null) {
                val match = URL_LINE.matcher(line)
                if (match.matches() && port.toString() == match.group(2)) candidate = match.group(1)
            }
        }
    }

    private class ProcessIdentity(val pid: Int, val parent: Int, val startTime: String)

    private companion object {
        const val ASSETS = "runtime/"
        const val RUNTIME_URL = "https://github.com/onyou668/dsh-mobile/releases/download/runtime-android-arm64-r17/rootfs-arm64-v8a.tar.xz"
        const val LOOPBACK = "127.0.0.1"
        const val START_TIMEOUT_MS = 120_000L
        const val BUFFER_SIZE = 128 * 1024
        const val MAX_OUTPUT_LINE = 4096
        const val HOST_PID_PREFIX = "nsh-runtime-pid:"
        const val PRIVATE_DIR_MODE = 0x1C0 // 0700
        const val ARCHIVE_MODE_MASK = 0x3FF // 01777
        val INSTALL_LOCK = Any()
        val SHA256 = Regex("[0-9a-f]{64}")
        val PROC_STAT_SEPARATOR = Pattern.compile(" ")
        val URL_LINE = Pattern.compile(
            """dsh web: (http://127\.0\.0\.1:([1-9][0-9]{0,4})/\?token=[A-Za-z0-9_-]+)""",
        )

        fun extract(tar: TarArchiveInputStream, stage: File, manifest: JSONObject, buffer: ByteArray, report: (Int) -> Unit) {
            val dirs = LinkedHashMap<String, Int>()
            val links = HashMap<String, String>()
            val entries = HashSet<String>()
            val expected = manifest.getJSONObject("entries")
            val expectedBytes = manifest.getLong("uncompressedBytes")
            var files = 0
            var fileBytes = 0L
            var reported = 70
            while (true) {
                val entry = tar.getNextEntry() ?: break
                checkInterrupted()
                if (!entry.isCheckSumOK() || entry.isSparse || !tar.canReadEntryData(entry)) {
                    throw IOException("Invalid local runtime archive entry")
                }
                val name = if (entry.isDirectory) entry.name.removeSuffix("/") else entry.name
                validateEntryName(name)
                val parent = parentName(name)
                if (!entries.add(name) || (parent.isNotEmpty() && parent !in dirs)) {
                    throw IOException("Local runtime archive contains a duplicate or unsafe parent")
                }
                val destination = File(stage, name)
                val mode = entry.mode and ARCHIVE_MODE_MASK
                when (entry.linkFlag) {
                    TarConstants.LF_DIR -> {
                        Os.mkdir(destination.path, PRIVATE_DIR_MODE)
                        dirs[name] = mode
                    }
                    TarConstants.LF_SYMLINK -> {
                        val link = entry.linkName
                        if (link.isEmpty() || link.startsWith('/') || '\u0000' in link) {
                            throw IOException("Local runtime archive contains an unsafe symbolic link")
                        }
                        links[name] = link
                    }
                    TarConstants.LF_NORMAL, TarConstants.LF_OLDNORM -> {
                        var remaining = entry.size
                        if (remaining < 0 || remaining > expectedBytes - fileBytes) {
                            throw IOException("Local runtime archive file size exceeds its manifest")
                        }
                        fileBytes += remaining
                        files++
                        FileOutputStream(destination).use { file ->
                            while (remaining > 0) {
                                checkInterrupted()
                                val read = tar.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                                if (read == -1) throw IOException("Truncated local runtime archive file")
                                file.write(buffer, 0, read)
                                remaining -= read
                                val percent = 70 + ((fileBytes - remaining) * 24 / expectedBytes).toInt()
                                if (percent > reported) {
                                    reported = percent
                                    report(percent)
                                }
                            }
                        }
                        Os.chmod(destination.path, mode)
                    }
                    else -> throw IOException("Unsupported local runtime archive entry type")
                }
            }
            if (fileBytes != expectedBytes || files != expected.getInt("file") ||
                dirs.size != expected.getInt("dir") || links.size != expected.getInt("symlink")
            ) {
                throw IOException("Local runtime archive contents do not match its manifest")
            }
            // Keep symlinks out of the staging tree until all file writes have completed.
            for ((name, target) in links) {
                validateLink(name, target, links)
                Os.symlink(target, File(stage, name).path)
            }
            for ((name, mode) in dirs.entries.toList().asReversed()) Os.chmod(File(stage, name).path, mode)
        }

        fun validateEntryName(name: String) {
            for (component in name.split('/')) {
                if (component.isEmpty() || component == "." || component == ".." || '\u0000' in component) {
                    throw IOException("Local runtime archive contains an unsafe path")
                }
            }
        }

        fun validateLink(name: String, target: String, links: Map<String, String>) {
            val resolved = ArrayDeque<String>()
            val parent = parentName(name)
            if (parent.isNotEmpty()) resolved.addAll(parent.split('/'))
            val pending = ArrayDeque(target.split('/'))
            var followed = 0
            while (pending.isNotEmpty()) {
                val component = pending.removeFirst()
                if (component.isEmpty() || component == ".") continue
                if (component == "..") {
                    if (resolved.pollLast() == null) throw IOException("Local runtime symbolic link escapes its root")
                    continue
                }
                resolved.addLast(component)
                val next = links[resolved.joinToString("/")] ?: continue
                // Linux stops resolution after 40 symbolic links, including cycles.
                if (++followed > 40) return
                resolved.removeLast()
                for (part in next.split('/').asReversed()) pending.addFirst(part)
            }
        }

        fun parentName(path: String): String = path.substringBeforeLast('/', "")

        fun expand(value: String, values: Map<String, String>): String =
            values.entries.fold(value) { expanded, (key, replacement) -> expanded.replace(key, replacement) }

        fun pickPort(): Int = ServerSocket().use { socket ->
            socket.bind(InetSocketAddress(InetAddress.getByName(LOOPBACK), 0))
            socket.localPort
        }

        fun waitForLogin(active: Running): String {
            val deadline = SystemClock.elapsedRealtime() + START_TIMEOUT_MS
            val root = URL("http", LOOPBACK, active.port, "/")
            while (SystemClock.elapsedRealtime() < deadline) {
                if (!active.process.isAlive) {
                    throw IOException("Local runtime exited during startup (code ${active.process.exitValue()})")
                }
                val url = active.candidate
                if (url != null) {
                    val probe = root.openConnection(Proxy.NO_PROXY) as HttpURLConnection
                    probe.instanceFollowRedirects = false
                    probe.connectTimeout = 500
                    probe.readTimeout = 1000
                    try {
                        if (probe.responseCode == HttpURLConnection.HTTP_UNAUTHORIZED && active.process.isAlive) {
                            return url
                        }
                    } catch (_: IOException) {
                        // The login URL can appear before the Web profile handles requests.
                    } finally {
                        probe.disconnect()
                    }
                } else if (active.stdoutClosed) {
                    throw IOException("Local runtime closed its startup output before reporting readiness")
                }
                Thread.sleep(100)
            }
            throw IOException("Local runtime startup timed out")
        }

        fun guestIdentity(pidFile: File, host: ProcessIdentity?): ProcessIdentity? {
            if (host == null) return null
            return try {
                if (!OsConstants.S_ISREG(Os.lstat(pidFile.path).st_mode)) return null
                FileInputStream(pidFile).use { input ->
                    val guest = identity(parsePid(readText(input, 32).trim { it <= '\u0020' }))
                    guest?.takeIf { it.parent == host.pid }
                }
            } catch (_: IOException) {
                null
            } catch (_: ErrnoException) {
                null
            }
        }

        fun identity(pid: Int): ProcessIdentity? {
            if (pid < 2 || pid == android.os.Process.myPid()) return null
            val proc = "/proc/$pid"
            return try {
                if (Os.stat(proc).st_uid != android.os.Process.myUid()) return null
                FileInputStream("$proc/stat").use { input ->
                    val stat = readText(input, 4096)
                    val end = stat.lastIndexOf(')')
                    if (end < 0 || end + 2 >= stat.length) return null
                    val fields = PROC_STAT_SEPARATOR.split(stat.substring(end + 2))
                    if (fields.size < 20) return null
                    ProcessIdentity(pid, parsePid(fields[1]), fields[19])
                }
            } catch (_: IOException) {
                null
            } catch (_: ErrnoException) {
                null
            }
        }

        fun signal(saved: ProcessIdentity?, signal: Int) {
            if (saved == null) return
            val current = identity(saved.pid) ?: return
            if (current.parent != saved.parent || current.startTime != saved.startTime) return
            try {
                Os.kill(saved.pid, signal)
            } catch (_: ErrnoException) {
                // The process may already have exited.
            }
        }

        fun parsePid(text: String): Int = try {
            Integer.parseInt(text)
        } catch (_: NumberFormatException) {
            -1
        }

        fun awaitExit(process: Process, millis: Long): Boolean {
            // Poll the process state so a platform implementation cannot block on tracees holding pipes.
            val deadline = SystemClock.elapsedRealtime() + millis
            while (process.isAlive && SystemClock.elapsedRealtime() < deadline) TimeUnit.MILLISECONDS.sleep(50)
            return !process.isAlive
        }

        fun checkInterrupted() {
            if (Thread.currentThread().isInterrupted) throw InterruptedException("Local runtime installation interrupted")
        }

        fun readText(input: InputStream, limit: Int): String {
            val result = ByteArrayOutputStream()
            val buffer = ByteArray(minOf(4096, limit))
            while (true) {
                val count = input.read(buffer)
                if (count == -1) break
                if (count > limit - result.size()) throw IOException("Local runtime metadata exceeds size limit")
                result.write(buffer, 0, count)
            }
            return result.toByteArray().toString(Charsets.UTF_8)
        }

        fun hex(bytes: ByteArray): String {
            val digits = "0123456789abcdef"
            return buildString(bytes.size * 2) {
                for (byte in bytes) {
                    val value = byte.toInt() and 0xff
                    append(digits[value ushr 4])
                    append(digits[value and 0x0f])
                }
            }
        }

        fun isDirectory(path: File): Boolean = try {
            OsConstants.S_ISDIR(Os.lstat(path.path).st_mode)
        } catch (error: ErrnoException) {
            if (error.errno != OsConstants.ENOENT) throw error
            false
        }

        fun ensureDirectory(path: File) {
            if (!path.mkdir() && !isDirectory(path)) throw IOException("Cannot create local runtime directory")
        }

        fun createStage(parent: File): File {
            val stage = File(parent, "stage-${UUID.randomUUID()}")
            Os.mkdir(stage.path, PRIVATE_DIR_MODE)
            return stage
        }

        fun unlinkIfPresent(file: File) {
            try {
                Os.remove(file.path)
            } catch (error: ErrnoException) {
                if (error.errno != OsConstants.ENOENT) throw error
            }
        }

        fun removeTreeQuietly(path: File) {
            try {
                if (isDirectory(path)) {
                    Os.chmod(path.path, PRIVATE_DIR_MODE)
                    path.listFiles()?.forEach(::removeTreeQuietly)
                    Os.remove(path.path)
                } else {
                    unlinkIfPresent(path)
                }
            } catch (_: ErrnoException) {
                // A failed cleanup cannot publish a partial rootfs.
            }
        }
    }
}
