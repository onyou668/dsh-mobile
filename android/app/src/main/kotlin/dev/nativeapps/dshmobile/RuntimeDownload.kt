package dev.nativeapps.dshmobile

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest

internal object RuntimeDownload {
    private const val TIMEOUT_MS = 30_000
    private const val MAX_REDIRECTS = 5
    private const val BUFFER_BYTES = 64 * 1024
    private const val PROGRESS_BYTES = 512 * 1024
    private val digestPattern = Regex("[0-9a-fA-F]{64}")
    private val contentRange = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)", RegexOption.IGNORE_CASE)
    private val redirectCodes = setOf(301, 302, 303, 307, 308)

    fun obtain(url: String, expectedBytes: Long, sha256: String, directory: File, report: (Long) -> Unit): File =
        obtain(url, expectedBytes, sha256, directory, report) { it.openConnection() as HttpURLConnection }

    @Synchronized
    internal fun obtain(
        url: String, expectedBytes: Long, sha256: String, directory: File, report: (Long) -> Unit,
        connect: (URL) -> HttpURLConnection,
    ): File {
        if (expectedBytes <= 0 || !digestPattern.matches(sha256)) {
            throw Failure("Invalid runtime download metadata")
        }
        val digest = sha256.lowercase()
        val source = requireHttps(parseUri(url))
        val name = "runtime-$expectedBytes-$digest.archive"
        val archive = File(directory, name)
        val partial = File(directory, "$name.part")
        try {
            Files.createDirectories(directory.toPath())
            if (archive.exists()) {
                if (verified(archive, expectedBytes, digest)) {
                    report(expectedBytes)
                    return archive
                }
                Files.delete(archive.toPath())
            }
            // An interrupted process can leave even a complete partial. The pins are authoritative
            // across retries, URL changes and redirects, so no server validator needs to be persisted.
            if (partial.length() > expectedBytes ||
                (partial.length() == expectedBytes && !verified(partial, expectedBytes, digest))
            ) {
                Files.delete(partial.toPath())
            }
            report(partial.length())
            if (partial.length() < expectedBytes) {
                transfer(source, expectedBytes, partial, report, connect)
                if (!verified(partial, expectedBytes, digest)) {
                    Files.delete(partial.toPath())
                    throw Failure("Runtime download checksum mismatch")
                }
            }
            RandomAccessFile(partial, "rw").use { it.fd.sync() }
            Files.move(partial.toPath(), archive.toPath(), ATOMIC_MOVE)
            return archive
        } catch (failure: Failure) {
            throw failure
        } catch (_: IOException) {
            // Platform exceptions may contain an expiring URL or private file path.
            throw Failure("Runtime download could not be completed")
        } catch (_: SecurityException) {
            throw Failure("Runtime download could not be completed")
        }
    }

    private fun transfer(
        source: URI, expectedBytes: Long, partial: File, report: (Long) -> Unit,
        connect: (URL) -> HttpURLConnection,
    ) {
        var offset = partial.length()
        while (offset < expectedBytes) {
            var target = source
            var redirects = 0
            while (true) {
                val connection = connect(target.toURL())
                try {
                    connection.instanceFollowRedirects = false
                    connection.useCaches = false
                    connection.connectTimeout = TIMEOUT_MS
                    connection.readTimeout = TIMEOUT_MS
                    connection.setRequestProperty("Accept-Encoding", "identity")
                    if (offset > 0) connection.setRequestProperty("Range", "bytes=$offset-")
                    val status = connection.responseCode
                    if (status in redirectCodes) {
                        if (redirects++ == MAX_REDIRECTS) throw Failure("Too many runtime download redirects")
                        val location = connection.getHeaderField("Location")
                            ?.takeIf { it.isNotBlank() } ?: throw Failure("Invalid runtime download redirect")
                        target = requireHttps(target.resolve(parseUri(location)))
                        continue
                    }
                    if (status == 416 && offset > 0) {
                        Files.delete(partial.toPath())
                        offset = 0
                        report(0)
                        break
                    }
                    val start = if (status == HttpURLConnection.HTTP_OK) 0L else offset
                    val end = responseEnd(connection, status, start, expectedBytes)
                    offset = append(connection, partial, start, end, offset, report)
                    break
                } finally {
                    connection.disconnect()
                }
            }
        }
    }

    // End is exclusive so all arithmetic remains bounded by the pinned file length.
    private fun responseEnd(connection: HttpURLConnection, status: Int, start: Long, expectedBytes: Long): Long {
        val range = connection.getHeaderField("Content-Range")
        val end = when (status) {
            HttpURLConnection.HTTP_OK -> {
                if (range != null) throw Failure("Invalid runtime download range")
                expectedBytes
            }
            HttpURLConnection.HTTP_PARTIAL -> {
                val match = range?.let(contentRange::matchEntire) ?: throw Failure("Invalid runtime download range")
                val (first, last, total) = match.destructured
                val inclusiveEnd = last.toLongOrNull() ?: throw Failure("Invalid runtime download range")
                if (start == 0L || first.toLongOrNull() != start || total.toLongOrNull() != expectedBytes ||
                    inclusiveEnd < start || inclusiveEnd >= expectedBytes
                ) throw Failure("Invalid runtime download range")
                inclusiveEnd + 1
            }
            else -> throw Failure("Runtime download request failed (HTTP $status)")
        }
        val encoding = connection.getHeaderField("Content-Encoding")
        if (encoding != null && !encoding.equals("identity", ignoreCase = true)) {
            throw Failure("Invalid runtime download encoding")
        }
        val length = connection.getHeaderField("Content-Length")
        if (length != null && length.toLongOrNull() != end - start) throw Failure("Invalid runtime download length")
        return end
    }

    private fun append(
        connection: HttpURLConnection, partial: File, start: Long, end: Long, previousOffset: Long,
        report: (Long) -> Unit,
    ): Long = connection.inputStream.use { input ->
        RandomAccessFile(partial, "rw").use { output ->
            output.setLength(start)
            output.seek(start)
            if (start != previousOffset) report(start)
            var offset = start
            var lastReport = start
            val buffer = ByteArray(BUFFER_BYTES)
            while (offset < end) {
                val count = input.read(buffer, 0, minOf(end - offset, buffer.size.toLong()).toInt())
                if (count < 0) throw Failure("Runtime download was interrupted")
                output.write(buffer, 0, count)
                offset += count
                if (offset < end && offset - lastReport >= PROGRESS_BYTES) {
                    report(offset)
                    lastReport = offset
                }
            }
            if (input.read() != -1) {
                output.setLength(start)
                throw Failure("Invalid runtime download length")
            }
            report(offset)
            offset
        }
    }

    private fun verified(file: File, expectedBytes: Long, sha256: String): Boolean {
        if (!file.isFile || file.length() != expectedBytes) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) } == sha256
    }

    private fun parseUri(value: String): URI = try {
        URI(value)
    } catch (_: URISyntaxException) {
        throw Failure("Invalid runtime download URL")
    }

    private fun requireHttps(uri: URI): URI {
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.host == null || uri.userInfo != null) {
            throw Failure("Runtime download requires an HTTPS URL without credentials")
        }
        return uri
    }

    private class Failure(message: String) : IOException(message)
}
