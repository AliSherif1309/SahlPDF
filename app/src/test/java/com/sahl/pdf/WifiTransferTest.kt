package com.sahl.pdf

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.nio.file.Files

class WifiTransferTest {

    /** Forces tiny 7-byte reads to exercise boundary-spanning across buffer refills. */
    private class TinyChunkInputStream(src: InputStream, private val maxChunk: Int = 7) : FilterInputStream(src) {
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            return super.read(b, off, minOf(len, maxChunk))
        }
    }

    @Test
    fun parseMultipartStream_streamsFilesAndFieldsAcrossSmallChunks() {
        val boundary = "----SahlBoundary123"
        val pdfBytes1 = ByteArray(100_000) { (it % 251).toByte() }
        val pdfBytes2 = "%PDF-1.4\nhello\n%%EOF".toByteArray(Charsets.ISO_8859_1)

        val head1 = "--$boundary\r\nContent-Disposition: form-data; name=\"code\"\r\n\r\n654321\r\n" +
            "--$boundary\r\nContent-Disposition: form-data; name=\"pdf\"; filename=\"big.pdf\"\r\nContent-Type: application/pdf\r\n\r\n"
        val mid = "\r\n--$boundary\r\nContent-Disposition: form-data; name=\"pdf\"; filename=\"small.pdf\"\r\nContent-Type: application/pdf\r\n\r\n"
        val tail = "\r\n--$boundary--\r\n"

        val full = head1.toByteArray(Charsets.ISO_8859_1) + pdfBytes1 +
            mid.toByteArray(Charsets.ISO_8859_1) + pdfBytes2 +
            tail.toByteArray(Charsets.ISO_8859_1)

        val tmpDir = Files.createTempDirectory("sahl_wifi_test").toFile()
        try {
            val parsed = WifiTransfer.parseMultipartStream(
                TinyChunkInputStream(ByteArrayInputStream(full), 7),
                full.size.toLong(),
                boundary,
                tmpDir,
            )
            assertEquals("654321", parsed.fields["code"])
            assertEquals(2, parsed.files.size)
            assertEquals("big.pdf", parsed.files[0].first)
            assertArrayEquals(pdfBytes1, parsed.files[0].second.readBytes())
            assertEquals("small.pdf", parsed.files[1].first)
            assertArrayEquals(pdfBytes2, parsed.files[1].second.readBytes())
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun lanInterfaceFilterAndUnicodeContentDisposition() {
        assertEquals(true, WifiTransfer.isLanInterfaceName("wlan0"))
        assertEquals(true, WifiTransfer.isLanInterfaceName("eth0"))
        assertEquals(false, WifiTransfer.isLanInterfaceName("rmnet_data0"))
        assertEquals(false, WifiTransfer.isLanInterfaceName("tun0"))
        assertEquals(false, WifiTransfer.isLanInterfaceName("ccmni1"))

        val header = WifiTransfer.contentDisposition("كتاب التوحيد.pdf")
        assertEquals(true, header.startsWith("attachment; filename=\""))
        assertEquals(true, header.contains("filename*=UTF-8''"))
        assertEquals(true, header.contains("%20"))
    }
}
