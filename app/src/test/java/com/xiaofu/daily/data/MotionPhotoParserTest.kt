package com.xiaofu.daily.data

import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MotionPhotoParserTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun parsesGoogleMotionPhotoV2Attributes() {
        val mp4 = buildFakeMp4(size = 8192, brand = "mp42")
        val xmp = """
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
              <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                <rdf:Description
                  xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
                  xmlns:Container="http://ns.google.com/photos/1.0/container/"
                  xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
                  GCamera:MotionPhoto="1"
                  GCamera:MotionPhotoVersion="1">
                  <Container:Directory>
                    <rdf:Seq>
                      <rdf:li rdf:parseType="Resource">
                        <Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary" Item:Length="0" Item:Padding="0"/>
                      </rdf:li>
                      <rdf:li rdf:parseType="Resource">
                        <Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="${mp4.size}" Item:Padding="0"/>
                      </rdf:li>
                    </rdf:Seq>
                  </Container:Directory>
                </rdf:Description>
              </rdf:RDF>
            </x:xmpmeta>
        """.trimIndent()

        val jpeg = buildFakeJpeg(xmp = xmp, bodySize = 1024)
        val file = writeBytes("v2_attr.jpg", jpeg, mp4)

        val info = MotionPhotoParser.parse(file)
        assertNotNull(info)
        assertEquals(jpeg.size.toLong(), info!!.videoOffset)
        assertEquals(mp4.size.toLong(), info.videoLength)
    }

    @Test
    fun parsesGoogleMotionPhotoV2WithGainMapAndElementStyle() {
        val gainMap = ByteArray(1200) { 0x55 }
        val mp4 = buildFakeMp4(size = 6400, brand = "isom")
        val xmp = """
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
              <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                <rdf:Description Camera:MotionPhoto="1">
                  <Container:Directory>
                    <rdf:Seq>
                      <rdf:li rdf:parseType="Resource">
                        <Container:Item>
                          <Item:Mime>image/jpeg</Item:Mime>
                          <Item:Semantic>Primary</Item:Semantic>
                        </Container:Item>
                      </rdf:li>
                      <rdf:li rdf:parseType="Resource">
                        <Container:Item>
                          <Item:Mime>image/jpeg</Item:Mime>
                          <Item:Semantic>GainMap</Item:Semantic>
                          <Item:Length>${gainMap.size}</Item:Length>
                        </Container:Item>
                      </rdf:li>
                      <rdf:li rdf:parseType="Resource">
                        <Container:Item>
                          <Item:Mime>video/mp4</Item:Mime>
                          <Item:Semantic>MotionPhoto</Item:Semantic>
                          <Item:Length>${mp4.size}</Item:Length>
                        </Container:Item>
                      </rdf:li>
                    </rdf:Seq>
                  </Container:Directory>
                </rdf:Description>
              </rdf:RDF>
            </x:xmpmeta>
        """.trimIndent()

        val jpeg = buildFakeJpeg(xmp = xmp, bodySize = 900)
        val file = writeBytes("v2_uhdr.jpg", jpeg, gainMap, mp4)

        val info = MotionPhotoParser.parse(file)
        assertNotNull(info)
        assertEquals((jpeg.size + gainMap.size).toLong(), info!!.videoOffset)
        assertEquals(mp4.size.toLong(), info.videoLength)
    }

    @Test
    fun parsesGoogleMotionPhotoV1MicroVideoOffset() {
        val mp4 = buildFakeMp4(size = 9000, brand = "mp42")
        val xmp = """
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
              <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                <rdf:Description GCamera:MicroVideo="1" GCamera:MicroVideoVersion="1" GCamera:MicroVideoOffset="${mp4.size}"/>
              </rdf:RDF>
            </x:xmpmeta>
        """.trimIndent()

        val jpeg = buildFakeJpeg(xmp = xmp, bodySize = 1024)
        val file = writeBytes("v1_micro.jpg", jpeg, mp4)

        val info = MotionPhotoParser.parse(file)
        assertNotNull(info)
        assertEquals(jpeg.size.toLong(), info!!.videoOffset)
        assertEquals(mp4.size.toLong(), info.videoLength)
    }

    @Test
    fun correctsSlightlyDriftedXmpOffsetWithinWindow() {
        val mp4 = buildFakeMp4(size = 7000, brand = "mp42")
        // 模拟部分厂商 XMP 偏移少算了 16 字节 padding
        val xmp = """<rdf:Description GCamera:MicroVideo="1" GCamera:MicroVideoOffset="${mp4.size + 16}"/>"""
        val jpeg = buildFakeJpeg(xmp = xmp, bodySize = 1024)
        val padding = ByteArray(16) { 0x00 }
        val file = writeBytes("v1_drift.jpg", jpeg, padding, mp4)

        val info = MotionPhotoParser.parse(file)
        assertNotNull(info)
        assertEquals((jpeg.size + padding.size).toLong(), info!!.videoOffset)
        assertEquals(mp4.size.toLong(), info.videoLength)
    }

    @Test
    fun parsesSamsungLegacyMotionPhotoMarker() {
        val jpeg = buildFakeJpeg(xmp = null, bodySize = 1024)
        val marker = "MotionPhoto_Data".toByteArray(Charsets.US_ASCII)
        val mp4 = buildFakeMp4(size = 6000, brand = "mp42")
        val file = writeBytes("samsung.jpg", jpeg, marker, mp4)

        val info = MotionPhotoParser.parse(file)
        assertNotNull(info)
        assertEquals((jpeg.size + marker.size).toLong(), info!!.videoOffset)
        assertEquals(mp4.size.toLong(), info.videoLength)
    }

    @Test
    fun parsesTrailingMp4WithoutXmpFallback() {
        val jpeg = buildFakeJpeg(xmp = null, bodySize = 1024)
        val mp4 = buildFakeMp4(size = 5500, brand = "qt  ")
        val file = writeBytes("vendor_raw.jpg", jpeg, mp4)

        val info = MotionPhotoParser.parse(file)
        assertNotNull(info)
        assertEquals(jpeg.size.toLong(), info!!.videoOffset)
        assertEquals(mp4.size.toLong(), info.videoLength)
    }

    @Test
    fun ignoresRegularStaticJpegAndUltraHdrWithoutVideo() {
        val staticJpeg = buildFakeJpeg(xmp = null, bodySize = 2048)
        assertNull(MotionPhotoParser.parse(writeBytes("static.jpg", staticJpeg)))

        val gainMap = ByteArray(1600) { 0x33 }
        val uhdrXmp = """
            <Container:Directory>
              <rdf:Seq>
                <rdf:li><Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary"/></rdf:li>
                <rdf:li><Container:Item Item:Mime="image/jpeg" Item:Semantic="GainMap" Item:Length="${gainMap.size}"/></rdf:li>
              </rdf:Seq>
            </Container:Directory>
        """.trimIndent()
        val uhdr = buildFakeJpeg(xmp = uhdrXmp, bodySize = 1024)
        assertNull(MotionPhotoParser.parse(writeBytes("uhdr_only.jpg", uhdr, gainMap)))
    }

    @Test
    fun rejectsBogusXmpOffsetPointingToNonMp4Data() {
        val garbage = ByteArray(8000) { 0x42 }
        val xmp = """<rdf:Description GCamera:MicroVideo="1" GCamera:MicroVideoOffset="${garbage.size}"/>"""
        val jpeg = buildFakeJpeg(xmp = xmp, bodySize = 1024)
        val file = writeBytes("fake_motion.jpg", jpeg, garbage)

        assertNull(MotionPhotoParser.parse(file))
    }

    private fun writeBytes(name: String, vararg chunks: ByteArray): File {
        val f = File(tmp.root, name)
        f.outputStream().use { out ->
            for (c in chunks) out.write(c)
        }
        return f
    }

    /** 构造最小合法 JPEG（SOI + 可选 APP1 XMP + SOS + 填充字节 + EOI） */
    private fun buildFakeJpeg(xmp: String?, bodySize: Int): ByteArray {
        val out = ByteArrayOutputStream()
        // SOI
        out.write(0xFF)
        out.write(0xD8)
        if (xmp != null) {
            val header = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.ISO_8859_1)
            val payload = xmp.toByteArray(Charsets.UTF_8)
            val segLen = 2 + header.size + payload.size
            out.write(0xFF)
            out.write(0xE1)
            out.write((segLen ushr 8) and 0xFF)
            out.write(segLen and 0xFF)
            out.write(header)
            out.write(payload)
        }
        // SOS
        out.write(0xFF)
        out.write(0xDA)
        out.write(0x00)
        out.write(0x02)
        out.write(ByteArray(bodySize) { 0x11 })
        // EOI
        out.write(0xFF)
        out.write(0xD9)
        return out.toByteArray()
    }

    /** 构造最小合法 MP4 容器头（24 字节 ftyp box + 剩余 moov box） */
    private fun buildFakeMp4(size: Int, brand: String): ByteArray {
        require(size >= 64)
        require(brand.length == 4)
        val buf = ByteArray(size)
        // ftyp box: size = 24
        writeIntBE(buf, 0, 24)
        buf[4] = 'f'.code.toByte()
        buf[5] = 't'.code.toByte()
        buf[6] = 'y'.code.toByte()
        buf[7] = 'p'.code.toByte()
        for (i in 0 until 4) buf[8 + i] = brand[i].code.toByte()
        // 紧随其后的 moov box
        writeIntBE(buf, 24, size - 24)
        buf[28] = 'm'.code.toByte()
        buf[29] = 'o'.code.toByte()
        buf[30] = 'o'.code.toByte()
        buf[31] = 'v'.code.toByte()
        return buf
    }

    private fun writeIntBE(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = ((value ushr 24) and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 16) and 0xFF).toByte()
        buf[offset + 2] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 3] = (value and 0xFF).toByte()
    }
}
