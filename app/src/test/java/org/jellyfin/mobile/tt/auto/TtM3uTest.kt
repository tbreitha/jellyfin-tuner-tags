package org.jellyfin.mobile.tt.auto

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class TtM3uTest {
    @Test
    fun `liest Name, Logo, Gruppe und Adresse`() {
        val text = "\uFEFF#EXTM3U url-tvg=\"http://epg.example/a.xml.gz, http://epg.example/b.xml\" x-generator=\"https://x\"\r\n" +
            "#EXTINF:-1 tvg-id=\"ard.de\" tvg-logo=\"https://logo/ard.png\" group-title=\"Deutschland\",Das Erste HD\r\n" +
            "https://example.org/ard/master.m3u8\r\n" +
            "#EXTINF:-1 tvg-name=\"Ersatzname\" group-title=\"News, Welt\",\r\n" +
            "#EXTVLCOPT:http-user-agent=Foo\r\n" +
            "http://example.org/stream.ts\r\n" +
            "#EXTINF:-1,Sender, mit Komma\r\n" +
            "#EXTGRP:Sonstiges\r\n" +
            "http://example.org/3\r\n" +
            "http://example.org/ohne/name.ts?x=1\r\n"
        val list = TtM3u.parse(text)
        assertEquals(4, list.size)
        assertEquals("Das Erste HD", list[0].name)
        assertEquals("https://logo/ard.png", list[0].logo)
        assertEquals("Deutschland", list[0].group)
        assertEquals("https://example.org/ard/master.m3u8", list[0].url)
        assertEquals(1, list[0].number)
        assertEquals("ard.de", list[0].tvgId)
        assertEquals(listOf("http://epg.example/a.xml.gz", "http://epg.example/b.xml"), TtM3u.epgUrls(text))
        assertEquals("Ersatzname", list[1].name)
        assertEquals("News, Welt", list[1].group)
        assertEquals("http://example.org/stream.ts", list[1].url)
        assertEquals("Sender, mit Komma", list[2].name)
        assertEquals("Sonstiges", list[2].group)
        assertEquals("name.ts", list[3].name)
        assertNull(list[3].logo)
        assertNull(list[3].group)
        assertEquals(4, list[3].number)
    }
}
