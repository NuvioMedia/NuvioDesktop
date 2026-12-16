package com.nuvio.app.core.format

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class HtmlEntitiesTest {

    @Test
    fun `basic named entities are decoded`() {
        assertEquals("& < > \" '", "&amp; &lt; &gt; &quot; &apos;".decodeHtmlEntities())
    }

    @Test
    fun `nbsp becomes a regular space and typographic entities are decoded`() {
        assertEquals("Ed O'Neill", "Ed&nbsp;O'Neill".decodeHtmlEntities())
        assertEquals(
            "’ — … é",
            "&rsquo; &mdash; &hellip; &eacute;".decodeHtmlEntities(),
        )
    }

    @Test
    fun `decimal and hex numeric references are decoded`() {
        assertEquals("'", "&#39;".decodeHtmlEntities())
        assertEquals("'", "&#x27;".decodeHtmlEntities())
        assertEquals("'", "&#X27;".decodeHtmlEntities())
        assertEquals("é", "&#233;".decodeHtmlEntities())
    }

    @Test
    fun `supplementary code points are written as a surrogate pair`() {
        assertEquals("😀", "&#x1F600;".decodeHtmlEntities())
        assertEquals("😀", "&#128512;".decodeHtmlEntities())
    }

    @Test
    fun `decoded output is never decoded twice`() {
        assertEquals("&apos;", "&amp;apos;".decodeHtmlEntities())
        assertEquals("&amp;", "&amp;amp;".decodeHtmlEntities())
    }

    @Test
    fun `unknown or malformed references are left untouched`() {
        listOf(
            "&bogus;",
            "Tom &amp Jerry",
            "&amp",
            "&;",
            "&#;",
            "&#xZZ;",
            "&#0;",
            "&#xD800;",
            "&#x110000;",
            "&#99999999999;",
            "Fast & Furious",
        ).forEach { input ->
            assertEquals(input, input.decodeHtmlEntities(), "Input: $input")
        }
    }

    @Test
    fun `text without an ampersand is returned as the same instance`() {
        val plain = "Ed O'Neill"
        assertSame(plain, plain.decodeHtmlEntities())
        assertEquals("Amélie 東京", "Amélie 東京".decodeHtmlEntities())
    }

    @Test
    fun `mixed named and numeric references are decoded in one pass`() {
        assertEquals("Tom & Jerry’s", "Tom &amp; Jerry&#8217;s".decodeHtmlEntities())
    }

    @Test
    fun `references at the very start and end of the text are decoded`() {
        assertEquals("<b>", "&lt;b&gt;".decodeHtmlEntities())
        assertEquals("'", "&apos;".decodeHtmlEntities())
        assertEquals(" ", "&nbsp;".decodeHtmlEntities())
    }

    @Test
    fun `adjacent references are all decoded`() {
        assertEquals("<>", "&lt;&gt;".decodeHtmlEntities())
        assertEquals("''", "&#39;&#x27;".decodeHtmlEntities())
        assertEquals("&&", "&&amp;".decodeHtmlEntities())
        assertEquals("&amp<", "&amp&lt;".decodeHtmlEntities())
    }

    @Test
    fun `a trailing or incomplete ampersand is left untouched`() {
        listOf(
            "&",
            "R&",
            "Tom &",
            "&#",
            "&#x",
            "&#x;",
            "&#x1F600",
            "& amp;",
            "&#-1;",
            "&#+39;",
            "&#3 9;",
        ).forEach { input ->
            assertEquals(input, input.decodeHtmlEntities(), "Input: $input")
        }
    }

    @Test
    fun `the highest valid code point is decoded and the next one is not`() {
        assertEquals("􏿿", "&#1114111;".decodeHtmlEntities())
        assertEquals("􏿿", "&#x10FFFF;".decodeHtmlEntities())
        assertEquals("􏿿", "&#x10ffff;".decodeHtmlEntities())
        assertEquals("𐀀", "&#x10000;".decodeHtmlEntities())
        assertEquals("￿", "&#xFFFF;".decodeHtmlEntities())
        assertEquals("&#1114112;", "&#1114112;".decodeHtmlEntities())
        assertEquals("&#x110000;", "&#x110000;".decodeHtmlEntities())
    }

    @Test
    fun `surrogate code points are left untouched`() {
        listOf("&#xDFFF;", "&#55296;", "&#57343;", "&#xD800;&#xDC00;").forEach { input ->
            assertEquals(input, input.decodeHtmlEntities(), "Input: $input")
        }
        assertEquals("퟿", "&#xD7FF;".decodeHtmlEntities())
        assertEquals("", "&#xE000;".decodeHtmlEntities())
    }

    @Test
    fun `numeric references are capped at seven decimal or six hex digits`() {
        assertEquals("'", "&#0000039;".decodeHtmlEntities())
        assertEquals("&#00000039;", "&#00000039;".decodeHtmlEntities())
        assertEquals("'", "&#x000027;".decodeHtmlEntities())
        assertEquals("&#x0000027;", "&#x0000027;".decodeHtmlEntities())
        assertEquals("&#xFFFFFFFF;", "&#xFFFFFFFF;".decodeHtmlEntities())
    }

    @Test
    fun `named entities are case sensitive`() {
        listOf("&AMP;", "&Apos;", "&LT;", "&NBSP;", "&EACUTE;").forEach { input ->
            assertEquals(input, input.decodeHtmlEntities(), "Input: $input")
        }
        assertEquals("É é", "&Eacute; &eacute;".decodeHtmlEntities())
    }

    @Test
    fun `a name longer than the scan bound is left untouched and later references still decode`() {
        val longName = "&" + "a".repeat(40) + ";"
        assertEquals(longName, longName.decodeHtmlEntities())

        val strayAmpersand = "Fast & " + "x".repeat(200) + " &amp; more"
        assertEquals("Fast & " + "x".repeat(200) + " & more", strayAmpersand.decodeHtmlEntities())
    }

    @Test
    fun `an encoded numeric reference is decoded only once`() {
        assertEquals("&#39;", "&amp;#39;".decodeHtmlEntities())
        assertEquals("&lt;", "&amp;lt;".decodeHtmlEntities())
    }

    @Test
    fun `text with an ampersand but no valid reference keeps its content`() {
        val input = "R&D & Fast & Furious"
        assertEquals(input, input.decodeHtmlEntities())
    }
}
