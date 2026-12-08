package org.keycloak.admin.api;

import java.util.Set;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

public class ListOptionsTest {

    @Test
    void testGetFieldsEmpty() {
        ListOptions options = new ListOptions();
        options.setFields(Set.of());
        assertEquals("", options.fields);
        assertEquals(Set.of(), options.getFields());
    }
    
    @Test
    void testGetFields() {
        ListOptions options = new ListOptions();
        options.fields = "a,b";
        assertEquals(Set.of("a", "b"), options.getFields());
    }

    @Test
    void testPaginationParameters() {
        ListOptions options = new ListOptions();
        assertNull(options.getLimit());
        assertNull(options.getOffset());

        options.setLimit(10);
        options.setOffset(5);
        assertEquals(10, options.getLimit());
        assertEquals(5, options.getOffset());

        options.limit = "abc";
        assertThrows(NumberFormatException.class, options::getLimit);
        options.offset = "";
        assertThrows(NumberFormatException.class, options::getOffset);
    }

    @Test
    void testAddSortFields() {
        ListOptions options = new ListOptions();
        options.addSortField("field");
        assertEquals("field", options.getSort());
        options.addSortField("field2", false);
        assertEquals("field,field2|DESC", options.getSort());
    }

}
