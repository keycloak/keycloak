package org.keycloak.cache;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.Test;
import org.junit.jupiter.api.Assertions;

public class ComputedKeyTest {

    @Test
    public void testComputedKeyWithStrings() {
        String k1 = ComputedKey.computeKey("realm", "type", "key1");
        Assertions.assertEquals(k1, ComputedKey.computeKey("realm", "type", "key1"));
        Assertions.assertNotEquals(k1, ComputedKey.computeKey("realm2", "type", "key1"));
        Assertions.assertNotEquals(k1, ComputedKey.computeKey("realm", "type2", "key1"));
        Assertions.assertNotEquals(k1, ComputedKey.computeKey("realm", "type", "key2"));
    }

    @Test
    public void testFieldBoundaries() {
        Assertions.assertNotEquals(ComputedKey.computeKey("ab", "c", "key"), ComputedKey.computeKey("a", "bc", "key"));
        Assertions.assertNotEquals(ComputedKey.computeKey("realm", "ab", "c"), ComputedKey.computeKey("realm", "a", "bc"));
        Assertions.assertNotEquals(ComputedKey.computeKey("realm", "type", Map.of("ab", "c")),
                ComputedKey.computeKey("realm", "type", Map.of("a", "bc")));
        Assertions.assertNotEquals(ComputedKey.computeKey("realm", "type", "abc"),
                ComputedKey.computeKey("realm", "type", Map.of("a", "bc")));
    }

    @Test
    public void testUnicodeAttributesInDifferentOrders() {
        var attributes = new LinkedHashMap<String, String>();
        attributes.put("名前", "東京");
        attributes.put("city", "Zürich");
        String key = ComputedKey.computeKey("réalm", "client", attributes);

        Assertions.assertTrue(key.matches("[A-Za-z0-9_-]{43}"));
        Assertions.assertEquals(key, ComputedKey.computeKey("réalm", "client", attributes.reversed()));
        attributes.put("名前", "京都");
        Assertions.assertNotEquals(key, ComputedKey.computeKey("réalm", "client", attributes));
    }

    @Test
    public void testComputedKeyWithAttributes() {
        String k1 = ComputedKey.computeKey("realm", "type", Map.of("one", "one", "two", "two"));
        Assertions.assertEquals(k1, ComputedKey.computeKey("realm", "type", Map.of("one", "one", "two", "two")));
        Assertions.assertEquals(k1, ComputedKey.computeKey("realm", "type", Map.of("two", "two", "one", "one")));
        Assertions.assertNotEquals(k1, ComputedKey.computeKey("realm2", "type", Map.of("one", "one", "two", "two")));
        Assertions.assertNotEquals(k1, ComputedKey.computeKey("realm", "type2", Map.of("one", "one", "two", "two")));
        Assertions.assertNotEquals(k1, ComputedKey.computeKey("realm", "type", Map.of("one2", "one", "two", "two")));
        Assertions.assertNotEquals(k1, ComputedKey.computeKey("realm", "type", Map.of("one", "one2", "two", "two")));
        Assertions.assertNotEquals(k1, ComputedKey.computeKey("realm", "type", Map.of("one", "one", "two2", "two")));
        Assertions.assertNotEquals(k1, ComputedKey.computeKey("realm", "type", Map.of("one", "one", "two", "two2")));
    }

}
