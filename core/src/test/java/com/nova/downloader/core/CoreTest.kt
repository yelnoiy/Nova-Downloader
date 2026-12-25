package com.nova.downloader.core

import org.junit.Assert.*
import org.junit.Test

class CoreTest {
    @Test fun `ad temizlenir ve uzunluk sinirlanir`() {
        assertEquals("a b c", Names.sanitize("a/b:c"))
        assertEquals("dosya", Names.sanitize("../"))
        assertTrue(Names.sanitize("ş".repeat(500)).toByteArray().size <= 180)
        assertEquals("Sanatçı/Eser 1", Names.sanitizeFolder("Sanatçı/../Eser: 1"))
    }

    @Test fun `sablon uygulanir`() {
        assertEquals("Film [1080p]", Names.apply("{baslik} [{kalite}]", "Film", quality = "1080p"))
        assertEquals("Eser_3", Names.apply("{baslik}", "Eser", index = 3))
        assertEquals("3 Eser", Names.apply("{sira} {baslik}", "Eser", index = 3))
    }

    @Test fun `baglanti ayiklanir`() {
        assertEquals("https://a.com/x?y=1", Urls.extract("Şuna bak: https://a.com/x?y=1."))
        assertEquals("https://a.com", Urls.normalize(" a.com "))
        assertNull(Urls.normalize("merhaba dünya"))
        assertNull(Urls.normalize("ftp://a.com"))
        assertTrue(Urls.hostIs("https://m.youtube.com/x", "youtube.com"))
        assertFalse(Urls.hostIs("https://notyoutube.com/x", "youtube.com"))
    }

    @Test fun `dosya adi basliktan okunur`() {
        assertEquals("öz.mp4", Names.fromDisposition("attachment; filename=\"x.mp4\"; filename*=UTF-8''%C3%B6z.mp4"))
        assertEquals("a b.zip", Names.fromDisposition("attachment; filename=\"a b.zip\""))
        assertEquals("a b.jpg", Names.fromUrl("https://x.com/i/a%20b.jpg?w=1"))
        assertEquals("mp4", FileTypes.extOf("https://x.com/v.MP4?t=1"))
    }

    @Test fun `hatalar siniflanir`() {
        assertEquals(ErrorKind.FORBIDDEN, Errors.fromHttp(403).kind)
        assertEquals(ErrorKind.EXPIRED, Errors.fromHttp(403, signedUrl = true).kind)
        assertEquals(30L, Errors.fromHttp(429, "30").retryAfterSec)
        assertEquals(ErrorKind.DRM, Errors.fromYtDlp("ERROR: [x] This video is DRM protected").kind)
        assertEquals(ErrorKind.LOGIN_REQUIRED, Errors.fromYtDlp("WARNING: a\nERROR: [Instagram] x: Requested content is not available, login required").kind)
        assertEquals(ErrorKind.STORAGE_FULL, Errors.from(java.io.IOException("write failed: ENOSPC")).kind)
    }
}
