package jp.co.soramitsu.ui_core.lit

import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class HeaderMarginsTest {

    private fun scene() = HeaderScene(view = null, bounds = { null }, topShare = { 1f }, draw = {})

    @After fun clear() {
        HeaderMargins.scene?.let(HeaderMargins::hide)
    }

    @Test fun `a header that goes leaves the margins empty`() {
        val header = scene()
        HeaderMargins.show(header)
        assertSame(header, HeaderMargins.scene)
        HeaderMargins.hide(header)
        assertNull(HeaderMargins.scene)
    }

    @Test fun `a header that goes after the next one came does not take it along`() {
        val first = scene()
        val next = scene()
        HeaderMargins.show(first)
        HeaderMargins.show(next)
        HeaderMargins.hide(first)
        assertSame(next, HeaderMargins.scene)
    }
}
