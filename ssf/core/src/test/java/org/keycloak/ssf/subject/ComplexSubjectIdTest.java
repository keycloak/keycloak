package org.keycloak.ssf.subject;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

class ComplexSubjectIdTest {

    /**
     * Guards {@link ComplexSubjectId#copy()} against members that are
     * added to the class later but forgotten in the copy: every member
     * field is discovered reflectively, so a new one fails this test
     * until {@code copy()} handles it.
     */
    @Test
    void copy_copiesEveryMember() throws Exception {
        ComplexSubjectId original = new ComplexSubjectId();
        List<Field> memberFields = memberFields();
        assertFalse(memberFields.isEmpty(), "expected ComplexSubjectId to declare subject members");
        for (Field field : memberFields) {
            OpaqueSubjectId member = new OpaqueSubjectId();
            member.setId(field.getName());
            field.set(original, member);
        }

        ComplexSubjectId copy = original.copy();

        assertNotSame(original, copy);
        for (Field field : memberFields) {
            assertSame(field.get(original), field.get(copy),
                    "copy() must copy the '" + field.getName() + "' member");
        }
    }

    @Test
    void copy_isIndependentOfTheOriginal() {
        ComplexSubjectId original = new ComplexSubjectId();
        OpaqueSubjectId user = new OpaqueSubjectId();
        original.setUser(user);
        original.setAttribute("custom", "value");

        ComplexSubjectId copy = original.copy();
        copy.setUser(new OpaqueSubjectId());
        copy.setAttribute("custom", "changed");

        assertSame(user, original.getUser(), "replacing a member on the copy must not affect the original");
        assertEquals("value", original.getAttributes().get("custom"),
                "changing an attribute on the copy must not affect the original");
        assertEquals(ComplexSubjectId.TYPE, copy.getFormat());
    }

    private static List<Field> memberFields() {
        List<Field> fields = new ArrayList<>();
        for (Field field : ComplexSubjectId.class.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers()) && SubjectId.class.isAssignableFrom(field.getType())) {
                field.setAccessible(true);
                fields.add(field);
            }
        }
        return fields;
    }
}
