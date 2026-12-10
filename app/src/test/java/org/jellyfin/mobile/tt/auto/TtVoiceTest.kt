package org.jellyfin.mobile.tt.auto

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class TtVoiceTest {
    private fun c(name: String, number: String? = null) = TtVoice.Candidate(listOfNotNull(number, name).joinToString("  "), name, number, name)

    private val channels = listOf(
        c("Das Erste HD", "1"), c("ZDF HD", "2"), c("ZDFneo HD", "3"), c("SAT.1 HD", "4"), c("ProSieben HD", "5"),
        c("RTL HD", "6"), c("RTLZWEI HD", "7"), c("Sky Sport Bundesliga 1", "20"), c("3sat HD", "8"),
    )

    private fun best(q: String, min: Int = 1) = TtVoice.best(q, channels, min)?.value

    @Test
    fun `findet Sender trotz Leerzeichen, HD und Füllwörtern`() {
        assertEquals("ZDF HD", best("ZDF"))
        assertEquals("ZDFneo HD", best("ZDF neo"))
        assertEquals("Das Erste HD", best("das Erste"))
        assertEquals("Das Erste HD", best("spiele den Sender Das Erste"))
        assertEquals("SAT.1 HD", best("Sat 1"))
        assertEquals("SAT.1 HD", best("Sat eins"))
        assertEquals("RTL HD", best("RTL"))
        assertEquals("RTLZWEI HD", best("RTL zwei"))
        assertEquals("3sat HD", best("3sat"))
    }

    @Test
    fun `Kanalnummer`() {
        assertEquals("ProSieben HD", best("Kanal 5"))
        assertEquals("Sky Sport Bundesliga 1", best("20"))
    }

    @Test
    fun `nichts Passendes`() {
        assertNull(best("Beatles", 70))
        assertNull(best("Arte"))
    }

    @Test
    fun `Suchbegriff für die Mediathek ohne Füllwörter`() {
        assertEquals("rosenheim cops", TtVoice.searchText("Spiele die Rosenheim-Cops auf Watchify"))
        assertEquals("avatar", TtVoice.searchText("spiel Avatar"))
    }

    @Test
    fun `Filmtitel vergleichen`() {
        val films = listOf("Avatar: The Way of Water", "Avatar", "Die Rosenheim-Cops").map { TtVoice.Candidate(it, it, null, it) }
        assertEquals("Avatar", TtVoice.best("Avatar", films, 50)?.value)
        assertEquals("Die Rosenheim-Cops", TtVoice.best("Rosenheim Cops", films, 50)?.value)
    }

    @Test
    fun `Pluto-Sender mit längerem Namen`() {
        val pluto = listOf(c("Comedy Central South Park"), c("Top Gear"), c("DAZN Darts x Pluto TV"), c("Pluto TV Snooker 900"), c("NFL Channel"))
        assertEquals("Comedy Central South Park", TtVoice.best("South Park", pluto, 70)?.value)
        assertEquals("Top Gear", TtVoice.best("Top Gear", pluto, 70)?.value)
        assertEquals("Pluto TV Snooker 900", TtVoice.best("Snooker", pluto, 70)?.value)
    }
}
