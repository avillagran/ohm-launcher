package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64

class LinkQrThemesTest {
    private val sampleSha = "a".repeat(64)
    private val sampleBgSha = "b".repeat(64)

    @Test
    fun base64StdDecodesCanonicalPaddedPayloadsAndRejectsInvalid() {
        val raw = byteArrayOf(0x00, 0x01, 0x7f, 0x80.toByte(), 0xff.toByte())
        val encoded = Base64.getEncoder().encodeToString(raw)
        assertArrayEquals(raw, LinkQrBase64Std.decode(encoded))

        val single = byteArrayOf(0x42)
        assertArrayEquals(single, LinkQrBase64Std.decode(Base64.getEncoder().encodeToString(single)))

        val two = byteArrayOf(0x42, 0x43)
        assertArrayEquals(two, LinkQrBase64Std.decode(Base64.getEncoder().encodeToString(two)))

        assertTrue(runCatching { LinkQrBase64Std.decode("") }.isFailure)
        assertTrue(runCatching { LinkQrBase64Std.decode("abc") }.isFailure)
        // Non-canonical trailing bits in 2-pad block (B = 000001 -> low 4 bits non-zero)
        assertTrue(runCatching { LinkQrBase64Std.decode("AB==") }.isFailure)
    }

    @Test
    fun parseCatalogDecodesValidOmarchySecureLinkCatalog() {
        val response = LinkQrResponse(
            id = "550e8400-e29b-41d4-a716-446655440000",
            ok = true,
            result = mapOf(
                "current" to "matte-black",
                "themes" to listOf(
                    mapOf(
                        "id" to "matte-black",
                        "name" to "Matte Black",
                        "theme" to mapOf(
                            "type" to "palette",
                            "sha256" to sampleSha,
                            "palette" to mapOf(
                                "name" to "Matte Black",
                                "mode" to "dark",
                                "colors" to mapOf(
                                    "background" to "#121212",
                                    "foreground" to "#eaeaea",
                                    "accent" to "#e68e0d",
                                ),
                            ),
                        ),
                        "background" to mapOf(
                            "sha256" to sampleBgSha,
                            "mime" to "image/jpeg",
                            "size" to LinkQrStrictJson.NumberToken("123456"),
                        ),
                    ),
                    mapOf(
                        "id" to "nord",
                        "name" to "Nord",
                        "theme" to mapOf(
                            "type" to "palette",
                            "sha256" to sampleSha,
                            "palette" to mapOf(
                                "name" to "Nord",
                                "mode" to "light",
                                "colors" to mapOf("background" to "#eceff4"),
                            ),
                        ),
                        "background" to null,
                    ),
                ),
            ),
            error = null,
        )

        val catalog = LinkQrThemesCodec.parseCatalog(response)
        assertEquals("matte-black", catalog.current)
        assertEquals(2, catalog.themes.size)
        val first = catalog.themes[0]
        assertEquals("matte-black", first.id)
        assertEquals("Matte Black", first.palette.name)
        assertEquals(OmarchyThemeMode.DARK, first.palette.mode)
        assertEquals("#e68e0d", first.palette.colors["accent"])
        assertNotNull(first.background)
        assertEquals("image/jpeg", first.background?.mime)
        assertEquals(123456L, first.background?.size)

        val second = catalog.themes[1]
        assertEquals(OmarchyThemeMode.LIGHT, second.palette.mode)
        assertNull(second.background)
    }

    @Test
    fun parseCatalogRejectsInvalidMimeOrOversizedAsset() {
        val badMime = LinkQrResponse(
            id = "550e8400-e29b-41d4-a716-446655440000",
            ok = true,
            result = mapOf(
                "current" to "nord",
                "themes" to listOf(
                    mapOf(
                        "id" to "nord",
                        "name" to "Nord",
                        "theme" to mapOf(
                            "type" to "palette",
                            "sha256" to sampleSha,
                            "palette" to mapOf(
                                "name" to "Nord",
                                "mode" to "dark",
                                "colors" to mapOf("background" to "#2e3440"),
                            ),
                        ),
                        "background" to mapOf(
                            "sha256" to sampleBgSha,
                            "mime" to "image/svg+xml",
                            "size" to LinkQrStrictJson.NumberToken("100"),
                        ),
                    ),
                ),
            ),
            error = null,
        )
        assertTrue(runCatching { LinkQrThemesCodec.parseCatalog(badMime) }.isFailure)
    }

    @Test
    fun downloadAssetReassemblesMultiChunkPngAndVerifiesHashAndMagic() {
        val pngHeader = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
        val body = ByteArray(70_000) { idx -> (idx % 251).toByte() }
        val full = pngHeader + body
        val sha = MessageDigest.getInstance("SHA-256").digest(full).joinToString("") { "%02x".format(it) }
        val bg = LinkQrThemeBackground(sha256 = sha, mime = "image/png", size = full.size.toLong())

        val seenRequests = mutableListOf<Pair<Int, Int>>()
        val downloaded = LinkQrThemesCodec.downloadAsset(bg) { offset, length ->
            seenRequests += offset to length
            val slice = full.copyOfRange(offset, offset + length)
            LinkQrResponse(
                id = "550e8400-e29b-41d4-a716-446655440000",
                ok = true,
                result = mapOf(
                    "sha256" to sha,
                    "mime" to "image/png",
                    "total" to LinkQrStrictJson.NumberToken(full.size.toString()),
                    "offset" to LinkQrStrictJson.NumberToken(offset.toString()),
                    "data" to Base64.getEncoder().encodeToString(slice),
                ),
                error = null,
            )
        }

        assertArrayEquals(full, downloaded)
        assertEquals(listOf(0 to 65_536, 65_536 to (full.size - 65_536)), seenRequests)
        assertTrue(LinkQrThemesCodec.verifyImageMagic(downloaded, "image/png"))
        assertFalse(LinkQrThemesCodec.verifyImageMagic(downloaded, "image/jpeg"))
    }

    @Test
    fun downloadAssetRejectsTamperedHash() {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 1, 2, 3)
        val wrongSha = "f".repeat(64)
        val bg = LinkQrThemeBackground(sha256 = wrongSha, mime = "image/png", size = png.size.toLong())

        val result = runCatching {
            LinkQrThemesCodec.downloadAsset(bg) { offset, length ->
                LinkQrResponse(
                    id = "550e8400-e29b-41d4-a716-446655440000",
                    ok = true,
                    result = mapOf(
                        "sha256" to wrongSha,
                        "mime" to "image/png",
                        "total" to LinkQrStrictJson.NumberToken(png.size.toString()),
                        "offset" to LinkQrStrictJson.NumberToken(offset.toString()),
                        "data" to Base64.getEncoder().encodeToString(png.copyOfRange(offset, offset + length)),
                    ),
                    error = null,
                )
            }
        }
        assertTrue(result.isFailure)
    }
}
