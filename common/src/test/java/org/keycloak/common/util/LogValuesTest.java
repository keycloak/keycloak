package org.keycloak.common.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class LogValuesTest {

    @Test
    public void nullValue() {
        assertEquals("null", LogValues.quote(null).toString());
    }

    @Test
    public void emptyValue() {
        assertEquals("''", LogValues.quote("").toString());
    }

    @Test
    public void simpleValue() {
        assertEquals("'my-client'", LogValues.quote("my-client").toString());
    }

    @Test
    public void escapesNewline() {
        assertEquals("'line1\\u000aline2'", LogValues.quote("line1\nline2").toString());
    }

    @Test
    public void escapesCarriageReturn() {
        assertEquals("'line1\\u000dline2'", LogValues.quote("line1\rline2").toString());
    }

    @Test
    public void escapesCrLf() {
        assertEquals("'a\\u000d\\u000ab'", LogValues.quote("a\r\nb").toString());
    }

    @Test
    public void escapesTab() {
        assertEquals("'a\\u0009b'", LogValues.quote("a\tb").toString());
    }

    @Test
    public void escapesSingleQuote() {
        assertEquals("'it\\'s'", LogValues.quote("it's").toString());
    }

    @Test
    public void escapesBackslash() {
        assertEquals("'C:\\\\path'", LogValues.quote("C:\\path").toString());
    }

    @Test
    public void escapesControlAndUnicode() {
        assertEquals("'\\u0000\\u001b[31m'", LogValues.quote("\u0000\u001b[31m").toString());
    }

    @Test
    public void truncatesLongValue() {
        String value = "a".repeat(300);
        assertEquals("'" + "a".repeat(255) + "...' (300 total)", LogValues.quote(value).toString());
    }

    @Test
    public void customMaxLength() {
        assertEquals("'abcde...' (10 total)", LogValues.quote("abcdefghij", 5).toString());
    }

    @Test
    public void exactMaxLengthNotTruncated() {
        assertEquals("'abc'", LogValues.quote("abc", 3).toString());
    }

    @Test
    public void printableAsciiPassesThrough() {
        String printable = " !#$%&()*+,-./0123456789:;<=>?@ABCDEFGHIJKLMNOPQRSTUVWXYZ[]^_`abcdefghijklmnopqrstuvwxyz{|}~";
        assertEquals("'" + printable + "'", LogValues.quote(printable).toString());
    }

    @Test
    public void del0x7fIsEscaped() {
        assertEquals("'\\u007f'", LogValues.quote("\u007f").toString());
    }

    @Test
    public void lazyEvaluation() {
        CharSequence quoted = LogValues.quote("test");
        assertEquals(6, quoted.length());
        assertEquals('\'', quoted.charAt(0));
        assertEquals("test", quoted.subSequence(1, 5).toString());
    }
}
