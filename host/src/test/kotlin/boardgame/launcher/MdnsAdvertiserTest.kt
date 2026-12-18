package boardgame.launcher

import kotlin.test.Test
import kotlin.test.assertEquals

class MdnsAdvertiserTest {
    @Test
    fun `normalizes hostname labels`() {
        assertEquals("boardgames", MdnsAdvertiser.normalizeHostname("boardgames"))
        assertEquals("boardgames", MdnsAdvertiser.normalizeHostname(" boardgames. "))
        assertEquals("boardgames", MdnsAdvertiser.normalizeHostname("boardgames.local"))
        assertEquals("boardgames", MdnsAdvertiser.normalizeHostname("BoardGames.LOCAL."))
        assertEquals("boardgames", MdnsAdvertiser.normalizeHostname(""))
        assertEquals("my-table", MdnsAdvertiser.normalizeHostname("my-table.local"))
    }
}
