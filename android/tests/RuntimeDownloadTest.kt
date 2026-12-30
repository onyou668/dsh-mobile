package dev.nativeapps.dshmobile

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.security.MessageDigest

// Compile this file and RuntimeDownload.kt together with kotlinc -include-runtime, then run the jar.
private const val SOURCE = "https://release.example.test/rootfs"
private val archive = "runtime archive".encodeToByteArray()
private val digest = MessageDigest.getInstance("SHA-256").digest(archive).joinToString("") { "%02x".format(it) }
private val size = archive.size.toLong()

fun main() {
    interruptedTransferResumesAndReusesVerifiedFile()
    ignoredRangeRestartsFromZero()
    unsatisfiableRangeRetriesFromZero()
    invalidRangeLeavesPartialUntouched()
    wrongDigestAndOversizedBodyAreDiscarded()
    redirectsRetainRangeAndRejectDowngrades()
    errorsDoNotExposeSignedUrls()
    println("RuntimeDownload: 7 tests passed")
}

private fun interruptedTransferResumesAndReusesVerifiedFile() = withDirectory { dir ->
    seedPartial(dir)
    val progress = mutableListOf<Long>()
    val file = obtain(dir, progress::add) { url ->
        Reply(url, 206, archive.copyOfRange(4, archive.size), mapOf(
            "Content-Range" to "bytes 4-${size - 1}/$size", "Content-Length" to "${size - 4}",
        )).verifyRequest(range = "bytes=4-")
    }
    check(progress == listOf(4L, size))
    check(file.readBytes().contentEquals(archive) && dir.listFiles()?.toList() == listOf(file))
    check(obtain(dir) { error("Verified archive should work offline") } == file)
}

private fun ignoredRangeRestartsFromZero() = withDirectory { dir ->
    seedPartial(dir)
    val progress = mutableListOf<Long>()
    val file = obtain(dir, progress::add) { url -> Reply(url, 200, archive).verifyRequest("bytes=4-") }
    check(progress == listOf(4L, 0L, size))
    check(file.readBytes().contentEquals(archive))
}

private fun unsatisfiableRangeRetriesFromZero() = withDirectory { dir ->
    seedPartial(dir)
    var requests = 0
    val file = obtain(dir) { url ->
        when (requests++) {
            0 -> Reply(url, 416).verifyRequest("bytes=4-")
            1 -> Reply(url, 200, archive).verifyRequest()
            else -> error("Unexpected request")
        }
    }
    check(requests == 2 && file.readBytes().contentEquals(archive))
}

private fun invalidRangeLeavesPartialUntouched() = withDirectory { dir ->
    seedPartial(dir)
    for (range in listOf("bytes 3-${size - 1}/$size", "bytes 4-$size/$size", "bytes 4-${size - 1}/${size + 1}")) {
        expectError("Invalid runtime download range") {
            obtain(dir) { url -> Reply(url, 206, headers = mapOf("Content-Range" to range)) }
        }
        check(dir.listFiles()?.single()?.readBytes()?.contentEquals(archive.copyOf(4)) == true)
    }
}

private fun wrongDigestAndOversizedBodyAreDiscarded() = withDirectory { dir ->
    expectError("Runtime download checksum mismatch") {
        obtain(dir) { url -> Reply(url, 200, ByteArray(archive.size)) }
    }
    check(dir.listFiles()?.isEmpty() == true)
    expectError("Invalid runtime download length") {
        obtain(dir) { url -> Reply(url, 200, archive + 0.toByte()) }
    }
    check(dir.listFiles()?.single()?.length() == 0L)
}

private fun redirectsRetainRangeAndRejectDowngrades() = withDirectory { dir ->
    seedPartial(dir)
    expectError("Runtime download requires an HTTPS URL without credentials") {
        obtain(dir) { url ->
            check(url.protocol == "https")
            Reply(url, 302, headers = mapOf("Location" to "http://release.example.test/archive"))
        }
    }
    val visited = mutableListOf<String>()
    val file = obtain(dir) { url ->
        visited += url.toString()
        when (url.path) {
            "/rootfs" -> Reply(url, 302, headers = mapOf("Location" to "/redirect")).verifyRequest("bytes=4-")
            "/redirect" -> Reply(url, 307, headers = mapOf("Location" to "https://cdn.example.test/assets"))
                .verifyRequest("bytes=4-")
            "/assets" -> Reply(url, 206, archive.copyOfRange(4, archive.size),
                mapOf("Content-Range" to "bytes 4-${size - 1}/$size")).verifyRequest("bytes=4-")
            else -> error("Unexpected request")
        }
    }
    check(visited == listOf(SOURCE, "https://release.example.test/redirect", "https://cdn.example.test/assets"))
    check(file.readBytes().contentEquals(archive))
}

private fun errorsDoNotExposeSignedUrls() = withDirectory { dir ->
    expectError("Runtime download could not be completed") {
        obtain(dir) { throw IOException("https://release.example.test/rootfs?signature=private") }
    }
}

private fun seedPartial(dir: File) {
    expectError("Runtime download was interrupted") {
        obtain(dir) { url -> Reply(url, 200, archive.copyOf(4)).verifyRequest() }
    }
    check(dir.listFiles()?.single()?.name?.endsWith(".part") == true)
}

private fun obtain(dir: File, report: (Long) -> Unit = {}, connect: (URL) -> HttpURLConnection): File =
    RuntimeDownload.obtain(SOURCE, size, digest, dir, report, connect)

private fun expectError(message: String, block: () -> Unit) {
    val failure = runCatching(block).exceptionOrNull()
    check(failure is IOException && failure.message == message && failure.cause == null) { failure ?: "Missing error" }
}

private fun withDirectory(block: (File) -> Unit) {
    val dir = Files.createTempDirectory("runtime-download-test").toFile()
    try {
        block(dir)
    } finally {
        dir.deleteRecursively()
    }
}

private class Reply(
    url: URL, private val status: Int, private val body: ByteArray = byteArrayOf(),
    private val headers: Map<String, String> = emptyMap(),
) : HttpURLConnection(url) {
    private var requestChecked = false
    private var expectedRange: String? = null

    fun verifyRequest(range: String? = null): Reply = apply {
        expectedRange = range
        requestChecked = true
    }

    override fun getResponseCode(): Int {
        check(!instanceFollowRedirects && !useCaches)
        check(getRequestProperty("Accept-Encoding") == "identity")
        if (requestChecked) check(getRequestProperty("Range") == expectedRange)
        return status
    }

    override fun getHeaderField(name: String): String? = headers[name]
    override fun getInputStream() = body.inputStream()
    override fun connect() = Unit
    override fun disconnect() = Unit
    override fun usingProxy() = false
}
