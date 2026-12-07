package org.keycloak.scim.filter;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.keycloak.scim.filter.FilterUtils.MAX_FILTER_DEPTH;
import static org.keycloak.scim.filter.FilterUtils.MAX_FILTER_LENGTH;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for SCIM filter parsing.
 *
 * @author <a href="mailto:sguilhen@redhat.com">Stefan Guilhen</a>
 */
public class FilterUtilsTest {

    @Test
    public void testSimpleEqualityFilter() {
        ScimFilterParser.FilterContext ctx = FilterUtils.parseFilter("userName eq \"john\"");
        assertNotNull(ctx);
        assertNotNull(ctx.expression());
    }

    @Test
    public void testCaseInsensitiveOperators() {
        // Test all case variations
        assertDoesNotThrow(() -> FilterUtils.parseFilter("userName EQ \"john\""));
        assertDoesNotThrow(() -> FilterUtils.parseFilter("userName eq \"john\""));
        assertDoesNotThrow(() -> FilterUtils.parseFilter("userName Eq \"john\""));

        assertDoesNotThrow(() -> FilterUtils.parseFilter("userName NE \"john\""));
        assertDoesNotThrow(() -> FilterUtils.parseFilter("userName CO \"john\""));
        assertDoesNotThrow(() -> FilterUtils.parseFilter("userName SW \"john\""));
        assertDoesNotThrow(() -> FilterUtils.parseFilter("userName EW \"john\""));
        assertDoesNotThrow(() -> FilterUtils.parseFilter("age GT 30"));
        assertDoesNotThrow(() -> FilterUtils.parseFilter("age GE 30"));
        assertDoesNotThrow(() -> FilterUtils.parseFilter("age LT 30"));
        assertDoesNotThrow(() -> FilterUtils.parseFilter("age LE 30"));
        assertDoesNotThrow(() -> FilterUtils.parseFilter("userName PR"));
    }

    @Test
    public void testLogicalOperators() {
        // AND
        assertDoesNotThrow(() -> FilterUtils.parseFilter("userName eq \"john\" and active eq true"));
        assertDoesNotThrow(() -> FilterUtils.parseFilter("userName eq \"john\" AND active eq true"));

        // OR
        assertDoesNotThrow(() -> FilterUtils.parseFilter("userName eq \"john\" or userName eq \"jane\""));
        assertDoesNotThrow(() -> FilterUtils.parseFilter("userName eq \"john\" OR userName eq \"jane\""));

        // NOT
        assertDoesNotThrow(() -> FilterUtils.parseFilter("not (userName eq \"john\")"));
        assertDoesNotThrow(() -> FilterUtils.parseFilter("NOT (userName eq \"john\")"));
    }

    @Test
    public void testComplexFilter() {
        String filter = "(userName eq \"john\" or userName eq \"jane\") and active eq true";
        ScimFilterParser.FilterContext ctx = FilterUtils.parseFilter(filter);
        assertNotNull(ctx);
    }

    @Test
    public void testPresentOperator() {
        ScimFilterParser.FilterContext ctx = FilterUtils.parseFilter("userName pr");
        assertNotNull(ctx);
    }

    @Test
    public void testStringComparison() {
        assertDoesNotThrow(() -> FilterUtils.parseFilter("userName co \"oh\""));
        assertDoesNotThrow(() -> FilterUtils.parseFilter("userName sw \"j\""));
        assertDoesNotThrow(() -> FilterUtils.parseFilter("userName ew \"n\""));
    }

    @Test
    public void testNumericComparison() {
        assertDoesNotThrow(() -> FilterUtils.parseFilter("age gt 30"));
        assertDoesNotThrow(() -> FilterUtils.parseFilter("age ge 30"));
        assertDoesNotThrow(() -> FilterUtils.parseFilter("age lt 50"));
        assertDoesNotThrow(() -> FilterUtils.parseFilter("age le 50"));
        assertDoesNotThrow(() -> FilterUtils.parseFilter("age eq 42"));
    }

    @Test
    public void testBooleanLiterals() {
        assertDoesNotThrow(() -> FilterUtils.parseFilter("active eq true"));
        assertDoesNotThrow(() -> FilterUtils.parseFilter("active eq false"));
        assertDoesNotThrow(() -> FilterUtils.parseFilter("active eq TRUE"));
        assertDoesNotThrow(() -> FilterUtils.parseFilter("active eq FALSE"));
    }

    @Test
    public void testNullLiteral() {
        assertDoesNotThrow(() -> FilterUtils.parseFilter("middleName eq null"));
        assertDoesNotThrow(() -> FilterUtils.parseFilter("middleName eq NULL"));
        assertDoesNotThrow(() -> FilterUtils.parseFilter("middleName ne null"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"co", "sw", "ew", "gt", "ge", "lt", "le"})
    public void testNullWithNonEqualityOperatorThrows(String op) {
        ScimFilterException e = assertThrows(ScimFilterException.class,
                () -> FilterUtils.parseFilter("userName %s null".formatted(op)));
        assertTrue(e.getMessage().contains(op));
    }

    @Test
    public void testNestedAttributes() {
        assertDoesNotThrow(() -> FilterUtils.parseFilter("name.givenName eq \"John\""));
        assertDoesNotThrow(() -> FilterUtils.parseFilter("name.familyName eq \"Doe\""));
        assertDoesNotThrow(() -> FilterUtils.parseFilter("emails[0].value eq \"john@example.com\""));
    }

    @Test
    public void testSchemaPrefix() {
        // Full URN schema prefix support
        assertDoesNotThrow(() -> FilterUtils.parseFilter(
            "urn:ietf:params:scim:schemas:core:2.0:User:userName eq \"john\""));

        // HTTP schema prefix
        assertDoesNotThrow(() -> FilterUtils.parseFilter(
            "http://example.com/schemas/User:userName eq \"john\""));

        // HTTPS schema prefix
        assertDoesNotThrow(() -> FilterUtils.parseFilter(
            "https://example.com/schemas/User:userName eq \"john\""));
    }

    @Test
    public void testOperatorPrecedence() {
        // NOT has highest precedence
        assertDoesNotThrow(() -> FilterUtils.parseFilter("not userName eq \"john\" and active eq true"));

        // AND has higher precedence than OR
        assertDoesNotThrow(() -> FilterUtils.parseFilter(
            "userName eq \"john\" and active eq true or userName eq \"jane\""));
    }

    @Test
    public void testParenthesesGrouping() {
        assertDoesNotThrow(() -> FilterUtils.parseFilter(
            "(userName eq \"john\" or userName eq \"jane\") and active eq true"));

        assertDoesNotThrow(() -> FilterUtils.parseFilter(
            "userName eq \"john\" or (userName eq \"jane\" and active eq true)"));
    }

    @Test
    public void testEscapedStrings() {
        assertDoesNotThrow(() -> FilterUtils.parseFilter("userName eq \"john\\\"doe\""));
        assertDoesNotThrow(() -> FilterUtils.parseFilter("path eq \"c:\\\\users\\\\john\""));

        assertEquals("quote\"here", FilterUtils.unescapeJsonString("quote\\\"here"));
        assertEquals("back\\slash", FilterUtils.unescapeJsonString("back\\\\slash"));
        assertEquals("no escapes", FilterUtils.unescapeJsonString("no escapes"));
    }

    @Test
    public void testUnescapeJsonStringDoesNotDoubleDecode() {
        assertEquals("\\n", FilterUtils.unescapeJsonString("\\\\n"));
        assertEquals("\\t", FilterUtils.unescapeJsonString("\\\\t"));
        assertEquals("\\r", FilterUtils.unescapeJsonString("\\\\r"));
    }

    @Test
    public void testUnescapeUnicodeEscape() {
        // \\uXXXX escapes are only recognized - not decoded - by the ANTLR lexer, so
        // unescapeJsonString must decode them like every other JSON escape.
        assertEquals("A", FilterUtils.unescapeJsonString("\\u0041"));
        assertEquals("ABC", FilterUtils.unescapeJsonString("\\u0041BC"));
        assertEquals("caf\u00e9", FilterUtils.unescapeJsonString("caf\\u00e9"));
        // interleaved with other escapes
        assertEquals("A\tB", FilterUtils.unescapeJsonString("\\u0041\\t\\u0042"));
        // a malformed \\u (too few hex digits) is left literal rather than throwing
        assertEquals("\\u12", FilterUtils.unescapeJsonString("\\u12"));
        // hex digits are case-insensitive
        assertEquals("\u00e9\u00E9", FilterUtils.unescapeJsonString("\\u00e9\\u00E9"));
        // only ASCII hex digits are accepted, unlike Integer.parseInt which also takes
        // a leading sign or non-ASCII Unicode digits - such escapes are left literal
        assertEquals("\\u+041", FilterUtils.unescapeJsonString("\\u+041"));
        assertEquals("\\u-041", FilterUtils.unescapeJsonString("\\u-041"));
        assertEquals("\\u\u0660\u0660\u0664\u0661", FilterUtils.unescapeJsonString("\\u\u0660\u0660\u0664\u0661"));
        assertEquals("\\u004G", FilterUtils.unescapeJsonString("\\u004G"));
    }

    @Test
    public void testExtractCompValueDecodesUnicodeEscape() {
        // end-to-end: the lexer keeps the \\uXXXX escape verbatim in the STRING token,
        // and extractCompValue must decode it
        ScimFilterParser.FilterContext ctx = FilterUtils.parseFilter("userName eq \"\\u0041b\\u0063\"");
        ScimFilterParser.ComparisonExpressionContext comparison =
                (ScimFilterParser.ComparisonExpressionContext) ctx.expression().andExpression().notExpression()
                        .atom().attributeExpression();
        assertEquals("\"\\u0041b\\u0063\"", comparison.compValue().STRING().getText());
        assertEquals("Abc", FilterUtils.extractCompValue(comparison.compValue()));
    }

    @Test
    public void testInvalidSyntax() {
        // Missing value
        ScimFilterException e1 = assertThrows(ScimFilterException.class,
            () -> FilterUtils.parseFilter("userName eq"));
        assertTrue(e1.getMessage().contains("Invalid filter syntax"));

        // Invalid operator
        ScimFilterException e2 = assertThrows(ScimFilterException.class,
            () -> FilterUtils.parseFilter("userName invalid \"john\""));
        assertTrue(e2.getMessage().contains("Invalid filter syntax"));

        // Mismatched parentheses
        ScimFilterException e3 = assertThrows(ScimFilterException.class,
            () -> FilterUtils.parseFilter("(userName eq \"john\""));
        assertTrue(e3.getMessage().contains("Invalid filter syntax"));
    }

    @Test
    public void testEmptyOrNullFilter() {
        assertThrows(ScimFilterException.class, () -> FilterUtils.parseFilter(null));
        assertThrows(ScimFilterException.class, () -> FilterUtils.parseFilter(""));
        assertThrows(ScimFilterException.class, () -> FilterUtils.parseFilter("   "));
    }

    @Test
    public void testComplexRealWorldFilters() {
        // Complex filter from SCIM spec
        assertDoesNotThrow(() -> FilterUtils.parseFilter(
            "userType eq \"Employee\" and (emails co \"example.com\" or emails.value co \"example.org\")"));

        // Multiple conditions
        assertDoesNotThrow(() -> FilterUtils.parseFilter(
            "userName sw \"J\" and active eq true and meta.created gt \"2024-01-01T00:00:00Z\""));

        // Negation with complex expression
        assertDoesNotThrow(() -> FilterUtils.parseFilter(
            "not (userName eq \"admin\" or userName eq \"root\")"));
    }

    @Test
    public void testWhitespaceHandling() {
        // Extra whitespace should be handled correctly
        assertDoesNotThrow(() -> FilterUtils.parseFilter("  userName   eq   \"john\"  "));
        assertDoesNotThrow(() -> FilterUtils.parseFilter("userName eq \"john\"and active eq true"));
        assertDoesNotThrow(() -> FilterUtils.parseFilter("userName eq \"john\" and active eq true"));
    }

    @Test
    public void testAttributePathWithArray() {
        assertDoesNotThrow(() -> FilterUtils.parseFilter("emails[0].value eq \"john@example.com\""));
        assertDoesNotThrow(() -> FilterUtils.parseFilter("phoneNumbers[0].value pr"));
    }

    @Test
    public void testDateTimeComparison() {
        assertDoesNotThrow(() -> FilterUtils.parseFilter(
            "meta.created gt \"2024-01-01T00:00:00Z\""));
        assertDoesNotThrow(() -> FilterUtils.parseFilter(
            "meta.lastModified le \"2024-12-31T23:59:59Z\""));
    }

    @Test
    public void testValuePathSimple() {
        // Simple value path with single condition
        assertDoesNotThrow(() -> FilterUtils.parseFilter("name[familyName eq \"Silva\"]"));
        assertDoesNotThrow(() -> FilterUtils.parseFilter("emails[value co \"example.com\"]"));
        assertDoesNotThrow(() -> FilterUtils.parseFilter("emails[type pr]"));
    }

    @Test
    public void testValuePathWithLogicalOperators() {
        // Value path with AND
        assertDoesNotThrow(() -> FilterUtils.parseFilter(
            "name[familyName eq \"Silva\" and givenName sw \"Jo\"]"));

        // Value path with OR
        assertDoesNotThrow(() -> FilterUtils.parseFilter(
            "emails[type eq \"work\" or type eq \"home\"]"));

        // Value path with NOT
        assertDoesNotThrow(() -> FilterUtils.parseFilter(
            "emails[not (type eq \"work\")]"));
    }

    @Test
    public void testValuePathCombinedWithRegularFilters() {
        // Value path combined with regular attribute expressions
        assertDoesNotThrow(() -> FilterUtils.parseFilter(
            "name[familyName eq \"Silva\"] and active eq true"));

        assertDoesNotThrow(() -> FilterUtils.parseFilter(
            "userName sw \"J\" or emails[type eq \"work\" and value co \"example.com\"]"));
    }

    @Test
    public void testValuePathWithParentheses() {
        // Parentheses inside value path
        assertDoesNotThrow(() -> FilterUtils.parseFilter(
            "emails[(type eq \"work\" or type eq \"home\") and value co \"example\"]"));
    }

    @Test
    public void testValuePathWithSchemaPrefix() {
        // Value path with schema-prefixed parent attribute
        assertDoesNotThrow(() -> FilterUtils.parseFilter(
            "urn:ietf:params:scim:schemas:core:2.0:User:name[familyName eq \"Silva\"]"));
    }

    @Test
    public void testFilterExceedingMaxLength() {
        String longFilter = "userName eq \"" + "a".repeat(MAX_FILTER_LENGTH) + "\"";
        ScimFilterException e = assertThrows(ScimFilterException.class,
                () -> FilterUtils.parseFilter(longFilter));
        assertTrue(e.getMessage().contains("maximum allowed length"));
    }

    @Test
    public void testFilterAtMaxLength() {
        // build a valid filter that is exactly at the limit
        String padding = "a".repeat(MAX_FILTER_LENGTH - "userName eq \"\"".length());
        String filter = "userName eq \"" + padding + "\"";
        assertEquals(MAX_FILTER_LENGTH, filter.length());
        assertDoesNotThrow(() -> FilterUtils.parseFilter(filter));
    }

    @Test
    public void testFilterExceedingMaxDepth() {
        // build a filter with nesting depth exceeding the limit: (((...(userName eq "a")...)))
        String filter = "(".repeat(MAX_FILTER_DEPTH + 1) + "userName eq \"a\"" + ")".repeat(MAX_FILTER_DEPTH + 1);
        ScimFilterException e = assertThrows(ScimFilterException.class,
                () -> FilterUtils.parseFilter(filter));
        assertTrue(e.getMessage().contains("maximum allowed nesting depth"));
    }

    @Test
    public void testFilterAtMaxDepth() {
        String filter = "(".repeat(MAX_FILTER_DEPTH) + "userName eq \"a\"" + ")".repeat(MAX_FILTER_DEPTH);
        assertDoesNotThrow(() -> FilterUtils.parseFilter(filter));
    }

    @Test
    public void testBracketsInsideStringLiteralsIgnored() {
        // parentheses and brackets inside quoted strings should not count towards nesting depth
        String filter = "userName eq \"((([[[)))]]\"";
        assertDoesNotThrow(() -> FilterUtils.parseFilter(filter));
    }

    @Test
    public void testValuePathDepthCountsTowardsLimit() {
        // value path brackets count as a nesting level
        // build: attr1[attr2[...attrN[x eq "a"]...]] with MAX_FILTER_DEPTH + 1 levels
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i <= MAX_FILTER_DEPTH; i++) {
            sb.append("attr").append(i).append("[");
        }
        sb.append("x eq \"a\"");
        for (int i = 0; i <= MAX_FILTER_DEPTH; i++) {
            sb.append("]");
        }
        ScimFilterException e = assertThrows(ScimFilterException.class,
                () -> FilterUtils.parseFilter(sb.toString()));
        assertTrue(e.getMessage().contains("maximum allowed nesting depth"));
    }
}
