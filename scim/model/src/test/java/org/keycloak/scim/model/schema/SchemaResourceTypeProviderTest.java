package org.keycloak.scim.model.schema;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.keycloak.models.UserModel;
import org.keycloak.scim.resource.group.Member;
import org.keycloak.scim.resource.schema.Schema;
import org.keycloak.scim.resource.schema.attribute.Attribute;
import org.keycloak.scim.resource.user.Email;
import org.keycloak.scim.resource.user.GroupMembership;
import org.keycloak.scim.resource.user.User;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class SchemaResourceTypeProviderTest {

    @Test
    public void testMultiValuedComplexAttributesExposeSubAttributes() {
        for (Class<?> type : List.of(Email.class, GroupMembership.class, Member.class)) {
            Attribute<UserModel, User> attribute = Attribute.<UserModel, User>complex("attr", type)
                    .multivalued().build().get(0);

            Schema.Attribute rep = SchemaResourceTypeProvider.createTopLevelAttribute(attribute, "attr");

            assertEquals("complex", rep.getType());
            assertNotNull(rep.getSubAttributes(), type.getSimpleName());
            Map<String, Schema.Attribute> subs = rep.getSubAttributes().stream()
                    .collect(Collectors.toMap(Schema.Attribute::getName, Function.identity()));
            assertEquals(5, subs.size());
            assertEquals("string", subs.get("value").getType());
            assertEquals("string", subs.get("display").getType());
            assertEquals("string", subs.get("type").getType());
            assertEquals("boolean", subs.get("primary").getType());
            assertEquals("reference", subs.get("$ref").getType());
        }
    }

    @Test
    public void testSimpleAttributeHasNoSubAttributes() {
        Attribute<UserModel, User> attribute = Attribute.<UserModel, User>simple("userName").build().get(0);

        assertNull(SchemaResourceTypeProvider.createTopLevelAttribute(attribute, "userName").getSubAttributes());
    }

    @Test
    public void testSubAttributeMutabilityRequirednessAndReferenceTypes() {
        Map<String, Schema.Attribute> emails = subAttributes(Email.class);
        Map<String, Schema.Attribute> groups = subAttributes(GroupMembership.class);
        Map<String, Schema.Attribute> members = subAttributes(Member.class);

        assertEquals("readWrite", emails.get("value").getMutability());
        assertFalse(emails.get("value").getRequired());
        assertNull(emails.get("$ref").getReferenceTypes());

        for (Map<String, Schema.Attribute> subs : List.of(emails, groups, members)) {
            for (String name : List.of("display", "type", "primary", "$ref")) {
                assertEquals("readOnly", subs.get(name).getMutability(), name);
                assertFalse(subs.get(name).getRequired(), name);
            }
        }

        for (Map<String, Schema.Attribute> subs : List.of(groups, members)) {
            assertEquals("immutable", subs.get("value").getMutability());
            assertTrue(subs.get("value").getRequired());
        }

        assertEquals(List.of("Group"), groups.get("$ref").getReferenceTypes());
        assertEquals(List.of("User"), members.get("$ref").getReferenceTypes());
    }

    private static Map<String, Schema.Attribute> subAttributes(Class<?> type) {
        Attribute<UserModel, User> attribute = Attribute.<UserModel, User>complex("attr", type)
                .multivalued().build().get(0);

        return SchemaResourceTypeProvider.createTopLevelAttribute(attribute, "attr").getSubAttributes().stream()
                .collect(Collectors.toMap(Schema.Attribute::getName, Function.identity()));
    }
}
