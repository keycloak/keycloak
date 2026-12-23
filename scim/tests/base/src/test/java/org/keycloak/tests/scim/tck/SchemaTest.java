package org.keycloak.tests.scim.tck;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.ws.rs.core.Response.Status;

import org.keycloak.representations.userprofile.config.UPAttribute;
import org.keycloak.representations.userprofile.config.UPAttributePermissions;
import org.keycloak.representations.userprofile.config.UPConfig;
import org.keycloak.scim.client.ScimClientException;
import org.keycloak.scim.protocol.response.ListResponse;
import org.keycloak.scim.resource.Scim;
import org.keycloak.scim.resource.schema.Schema;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.userprofile.config.UPConfigUtils;

import org.junit.jupiter.api.Test;

import static org.keycloak.scim.model.user.AbstractUserModelSchema.ANNOTATION_SCIM_SCHEMA_ATTRIBUTE;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest
public class SchemaTest extends AbstractScimTest {

    @Test
    public void testGetAllSchemas() {
        addEnterpriseUserUserProfileAttributes();
        String customSchema = "urn:my:params:scim:schemas:extension:custom:1.0:User";
        addOrReplaceUPAttribute(customSchema, "myattribute");

        ListResponse<Schema> response = client.schemas().getAll();

        assertNotNull(response);
        assertNotNull(response.getResources());
        assertEquals(4, response.getTotalResults());
        assertEquals(4, response.getResources().size());

        // Verify all expected schemas are present
        List<String> schemaIds = response.getResources().stream()
                .map(Schema::getId)
                .toList();

        assertTrue(schemaIds.contains(Scim.USER_CORE_SCHEMA));
        assertTrue(schemaIds.contains(Scim.GROUP_CORE_SCHEMA));
        assertTrue(schemaIds.contains(Scim.ENTERPRISE_USER_SCHEMA));
        assertTrue(schemaIds.contains(customSchema));
    }

    @Test
    public void testSchemasWithNoAttributesNotReturned() {
        // Extension schemas with no user profile attributes mapped should not be returned
        // (e.g., EnterpriseUser schema when no UP attributes have the kc.scim.schema.attribute annotation)
        ListResponse<Schema> response = client.schemas().getAll();

        assertNotNull(response);
        assertNotNull(response.getResources());

        List<String> schemaIds = response.getResources().stream()
                .map(Schema::getId)
                .toList();

        // Core schemas are always present regardless of attributes
        assertTrue(schemaIds.contains(Scim.USER_CORE_SCHEMA));
        assertTrue(schemaIds.contains(Scim.GROUP_CORE_SCHEMA));

        // EnterpriseUser schema should not be listed when no UP attributes are mapped to it
        assertFalse(schemaIds.contains(Scim.ENTERPRISE_USER_SCHEMA),
                "Schemas with no attributes should not be returned from the /Schemas endpoint");

        // Only core schemas should be returned
        assertEquals(2, response.getTotalResults());

        // After adding enterprise user attributes, the schema should appear
        addEnterpriseUserUserProfileAttributes();
        response = client.schemas().getAll();
        schemaIds = response.getResources().stream()
                .map(Schema::getId)
                .toList();
        assertTrue(schemaIds.contains(Scim.ENTERPRISE_USER_SCHEMA),
                "Schema should be returned once attributes are mapped to it");
    }

    @Test
    public void testGetUserCoreSchema() {
        Schema schema = client.schemas().get(Scim.USER_CORE_SCHEMA);

        assertNotNull(schema);
        assertEquals(Scim.USER_CORE_SCHEMA, schema.getId());
        assertEquals("User", schema.getName());
        assertEquals("User Account", schema.getDescription());
        assertNotNull(schema.getAttributes());
        assertFalse(schema.getAttributes().isEmpty());

        // Verify ALL expected attributes are present (extracted from UserCoreModelSchema)
        Set<String> attributeNames = schema.getAttributes().stream()
                .map(Schema.Attribute::getName)
                .collect(Collectors.toSet());

        assertEquals(15, attributeNames.size(), "User schema should have exactly 15 attributes");

        assertAttribute(findAttribute(schema, "userName"), "string", false, true, false, "readWrite", "server");
        assertAttribute(findAttribute(schema, "emails"), "complex", true, false, false, "readWrite", "global");
        assertAttribute(findAttribute(schema, "name"), "complex", false, false, false, "readWrite", "none");
        assertAttribute(findAttribute(schema, "displayName"), "string", false, false, false, "readWrite", "none");
        assertAttribute(findAttribute(schema, "title"), "string", false, false, false, "readWrite", "none");
        assertAttribute(findAttribute(schema, "externalId"), "string", false, false, true, "readWrite", "none");
        assertAttribute(findAttribute(schema, "userType"), "string", false, false, false, "readWrite", "none");
        assertAttribute(findAttribute(schema, "nickName"), "string", false, false, false, "readWrite", "none");
        assertAttribute(findAttribute(schema, "locale"), "string", false, false, false, "readWrite", "none");
        assertAttribute(findAttribute(schema, "timezone"), "string", false, false, false, "readWrite", "none");
        assertAttribute(findAttribute(schema, "preferredLanguage"), "string", false, false, false, "readWrite", "none");
        assertAttribute(findAttribute(schema, "profileUrl"), "string", false, false, false, "readWrite", "none");
        assertAttribute(findAttribute(schema, "active"), "boolean", false, false, false, "readWrite", "none");
        assertAttribute(findAttribute(schema, "groups"), "complex", true, false, false, "readWrite", "none");
        assertAttribute(findAttribute(schema, "roles"), "complex", true, false, false, "readOnly", "none");
        assertEquals("default", findAttribute(schema, "emails").getReturned());
        assertEquals("request", findAttribute(schema, "groups").getReturned());
        assertEquals("request", findAttribute(schema, "roles").getReturned());
        assertNull(findAttribute(schema, "userName").getSubAttributes());

        // Verify name sub-attributes
        Schema.Attribute name = findAttribute(schema, "name");
        assertNotNull(name.getSubAttributes(), "name should have sub-attributes");
        Set<String> nameSubAttrNames = name.getSubAttributes().stream()
                .map(Schema.Attribute::getName)
                .collect(Collectors.toSet());
        assertTrue(nameSubAttrNames.contains("givenName"));
        assertTrue(nameSubAttrNames.contains("familyName"));
        assertTrue(nameSubAttrNames.contains("middleName"));
        assertTrue(nameSubAttrNames.contains("honorificPrefix"));
        assertTrue(nameSubAttrNames.contains("honorificSuffix"));
        assertTrue(nameSubAttrNames.contains("formatted"));
        for (Schema.Attribute subAttr : name.getSubAttributes()) {
            assertSubAttribute(subAttr, "string", false, "readWrite");
        }

        assertMultiValuedComplexSubAttributes(findAttribute(schema, "emails"), "readWrite", false, null);
        assertMultiValuedComplexSubAttributes(findAttribute(schema, "groups"), "immutable", true, List.of("Group"));
        assertMultiValuedComplexSubAttributes(findAttribute(schema, "roles"), "readOnly", false, null);
    }

    @Test
    public void testGetGroupCoreSchema() {
        Schema schema = client.schemas().get(Scim.GROUP_CORE_SCHEMA);

        assertNotNull(schema);
        assertEquals(Scim.GROUP_CORE_SCHEMA, schema.getId());
        assertEquals("Group", schema.getName());
        assertEquals("Group", schema.getDescription());
        assertNotNull(schema.getAttributes());

        Set<String> attributeNames = schema.getAttributes().stream()
                .map(Schema.Attribute::getName)
                .collect(Collectors.toSet());

        assertEquals(3, attributeNames.size(), "Group schema should have exactly 3 attributes");

        assertAttribute(findAttribute(schema, "displayName"), "string", false, false, false, "readWrite", "none");
        assertAttribute(findAttribute(schema, "externalId"), "string", false, false, true, "immutable", "none");
        assertAttribute(findAttribute(schema, "members"), "complex", true, false, false, "readWrite", "none");
        assertEquals("request", findAttribute(schema, "members").getReturned());

        assertMultiValuedComplexSubAttributes(findAttribute(schema, "members"), "immutable", true, List.of("User"));
    }

    @Test
    public void testGetEnterpriseUserSchema() {
        addEnterpriseUserUserProfileAttributes();
        Schema schema = client.schemas().get(Scim.ENTERPRISE_USER_SCHEMA);

        assertNotNull(schema);
        assertEquals(Scim.ENTERPRISE_USER_SCHEMA, schema.getId());
        assertEquals("EnterpriseUser", schema.getName());
        assertEquals("Enterprise User", schema.getDescription());
        assertNotNull(schema.getAttributes());

        Set<String> attributeNames = schema.getAttributes().stream()
                .map(Schema.Attribute::getName)
                .collect(Collectors.toSet());

        assertEquals(6, attributeNames.size(), "Enterprise User schema should have exactly 6 attributes");

        // Simple string attributes
        assertAttribute(findAttribute(schema, "employeeNumber"), "string", false, false, false, "readWrite", "none");
        assertAttribute(findAttribute(schema, "costCenter"), "string", false, false, false, "readWrite", "none");
        assertAttribute(findAttribute(schema, "organization"), "string", false, false, false, "readWrite", "none");
        assertAttribute(findAttribute(schema, "division"), "string", false, false, false, "readWrite", "none");
        assertAttribute(findAttribute(schema, "department"), "string", false, false, false, "readWrite", "none");

        // Manager is a complex attribute with sub-attributes
        assertAttribute(findAttribute(schema, "manager"), "complex", false, false, false, "readWrite", "none");
        Schema.Attribute manager = findAttribute(schema, "manager");
        assertNotNull(manager.getSubAttributes(), "manager should have sub-attributes");
        Set<String> managerSubAttrNames = manager.getSubAttributes().stream()
                .map(Schema.Attribute::getName)
                .collect(Collectors.toSet());
        assertTrue(managerSubAttrNames.contains("value"));
        assertTrue(managerSubAttrNames.contains("displayName"));
        for (Schema.Attribute subAttr : manager.getSubAttributes()) {
            assertSubAttribute(subAttr, "string", false, "readWrite");
        }
    }

    @Test
    public void testGetCustomSchema() {
        String fooSchema = "urn:my:params:scim:schemas:extension:custom:1.0:User";
        addOrReplaceUPAttribute(fooSchema, "myattribute");
        addOrReplaceUPAttribute(fooSchema, "team");

        String barSchema = "urn:my:params:scim:schemas:extension:other:1.0:User";
        addOrReplaceUPAttribute(barSchema, "other");

        Schema schema = client.schemas().get(fooSchema);
        assertNotNull(schema);
        assertEquals(fooSchema, schema.getId());
        assertEquals(fooSchema, schema.getName());
        assertNull(schema.getDescription());
        assertNotNull(schema.getAttributes());
        Set<String> attributeNames = schema.getAttributes().stream()
                .map(Schema.Attribute::getName)
                .collect(Collectors.toSet());
        assertEquals(2, attributeNames.size());
        assertAttribute(findAttribute(schema, "myattribute"), "string", false, false, false, "readWrite", "none");
        assertAttribute(findAttribute(schema, "team"), "string", false, false, false, "readWrite", "none");

        schema = client.schemas().get(barSchema);
        attributeNames = schema.getAttributes().stream()
                .map(Schema.Attribute::getName)
                .collect(Collectors.toSet());
        assertEquals(1, attributeNames.size());
        // Simple string attributes
        assertAttribute(findAttribute(schema, "other"), "string", false, false, false, "readWrite", "none");
    }

    @Test
    public void testGetCustomSchemaWithMultivaluedComplexAttribute() {
        String customSchema = "urn:my:params:scim:schemas:extension:custom-multi:1.0:User";

        UPConfig upConfig = realm.admin().users().userProfile().getConfiguration();

        UPAttribute assuranceAttribute = new UPAttribute("assurance", Map.of(
                ANNOTATION_SCIM_SCHEMA_ATTRIBUTE, customSchema + ":assurance.value"));
        assuranceAttribute.setMultivalued(true);
        assuranceAttribute.setPermissions(new UPAttributePermissions(Set.of(UPConfigUtils.ROLE_ADMIN), Set.of(UPConfigUtils.ROLE_ADMIN)));
        upConfig.addOrReplaceAttribute(assuranceAttribute);

        UPAttribute affiliationAttribute = new UPAttribute("affiliation", Map.of(
                ANNOTATION_SCIM_SCHEMA_ATTRIBUTE, customSchema + ":affiliation"));
        affiliationAttribute.setMultivalued(true);
        affiliationAttribute.setPermissions(new UPAttributePermissions(Set.of(UPConfigUtils.ROLE_ADMIN), Set.of(UPConfigUtils.ROLE_ADMIN)));
        upConfig.addOrReplaceAttribute(affiliationAttribute);

        realm.admin().users().userProfile().update(upConfig);

        try {
            Schema schema = client.schemas().get(customSchema);
            assertNotNull(schema);
            assertEquals(customSchema, schema.getId());

            Set<String> attributeNames = schema.getAttributes().stream()
                    .map(Schema.Attribute::getName)
                    .collect(Collectors.toSet());
            assertEquals(2, attributeNames.size());
            assertTrue(attributeNames.contains("assurance"));
            assertTrue(attributeNames.contains("affiliation"));

            assertAttribute(findAttribute(schema, "affiliation"), "string", true, false, false, "readWrite", "none");

            Schema.Attribute assurance = findAttribute(schema, "assurance");
            assertAttribute(assurance, "complex", true, false, false, "readWrite", "none");
            assertNotNull(assurance.getSubAttributes(), "assurance should have sub-attributes");
            assertEquals(1, assurance.getSubAttributes().size());
            assertSubAttribute(assurance.getSubAttributes().get(0), "string", false, "readWrite");
            assertEquals("value", assurance.getSubAttributes().get(0).getName());
        } finally {
            upConfig.removeAttribute("assurance");
            upConfig.removeAttribute("affiliation");
            realm.admin().users().userProfile().update(upConfig);
        }
    }

    @Test
    public void testNoDuplicateAttributes() {
        // Verify that attributes are not duplicated even when multiple SCIM paths
        // map to the same top-level attribute

        Schema userSchema = client.schemas().get(Scim.USER_CORE_SCHEMA);
        List<String> attributeNames = userSchema.getAttributes().stream()
                .map(Schema.Attribute::getName)
                .toList();

        // Check for duplicates
        Set<String> uniqueNames = Set.copyOf(attributeNames);
        assertEquals(uniqueNames.size(), attributeNames.size(),
                "Schema should not have duplicate attribute names");

        // Specifically verify 'name' appears only once (not once per name.* path)
        long nameCount = attributeNames.stream()
                .filter("name"::equals)
                .count();
        assertEquals(1, nameCount, "name attribute should appear exactly once");

        // Verify EnterpriseUser manager appears only once
        addEnterpriseUserUserProfileAttributes();
        Schema enterpriseSchema = client.schemas().get(Scim.ENTERPRISE_USER_SCHEMA);
        List<String> enterpriseNames = enterpriseSchema.getAttributes().stream()
                .map(Schema.Attribute::getName)
                .toList();
        long managerCount = enterpriseNames.stream()
                .filter("manager"::equals)
                .count();
        assertEquals(1, managerCount, "manager attribute should appear exactly once");
    }

    @Test
    public void testFilterForbidden() {
        ScimClientException e = assertThrows(ScimClientException.class,
                () -> client.schemas().doPost("id eq \"test\"", null, null));
        assertEquals(Status.FORBIDDEN.getStatusCode(), e.getError().getStatusInt());
    }

    // Helper method to find attribute by name
    private Schema.Attribute findAttribute(Schema schema, String name) {
        return schema.getAttributes().stream()
                .filter(attr -> name.equals(attr.getName()))
                .findFirst()
                .orElse(null);
    }

    private void assertAttribute(Schema.Attribute attribute, String type, boolean multiValued,
                                  boolean required, boolean caseExact, String mutability, String uniqueness) {
        assertNotNull(attribute, "attribute should not be null");
        assertEquals(type, attribute.getType(), attribute.getName() + " type");
        assertEquals(multiValued, attribute.getMultiValued(), attribute.getName() + " multiValued");
        assertEquals(required, attribute.getRequired(), attribute.getName() + " required");
        assertEquals(caseExact, attribute.getCaseExact(), attribute.getName() + " caseExact");
        assertEquals(mutability, attribute.getMutability(), attribute.getName() + " mutability");
        assertEquals(uniqueness, attribute.getUniqueness(), attribute.getName() + " uniqueness");
    }

    private void assertSubAttribute(Schema.Attribute subAttribute, String type, boolean multiValued, String mutability) {
        assertNotNull(subAttribute, "sub-attribute should not be null");
        assertEquals(type, subAttribute.getType(), subAttribute.getName() + " sub-attribute type");
        assertEquals(multiValued, subAttribute.getMultiValued(), subAttribute.getName() + " sub-attribute multiValued");
        assertEquals(mutability, subAttribute.getMutability(), subAttribute.getName() + " sub-attribute mutability");
    }

    private void assertMultiValuedComplexSubAttributes(Schema.Attribute attribute, String valueMutability,
                                                       boolean valueRequired, List<String> referenceTypes) {
        assertNotNull(attribute);
        assertNotNull(attribute.getSubAttributes());

        Map<String, Schema.Attribute> subAttributes = attribute.getSubAttributes().stream()
                .collect(Collectors.toMap(Schema.Attribute::getName, subAttribute -> subAttribute));

        assertEquals(5, subAttributes.size());
        assertSubAttribute(subAttributes.get("value"), "string", false, valueMutability);
        assertEquals(valueRequired, subAttributes.get("value").getRequired());
        assertSubAttribute(subAttributes.get("display"), "string", false, "readOnly");
        assertSubAttribute(subAttributes.get("type"), "string", false, "readOnly");
        assertSubAttribute(subAttributes.get("primary"), "boolean", false, "readOnly");
        assertSubAttribute(subAttributes.get("$ref"), "reference", false, "readOnly");
        assertEquals(referenceTypes, subAttributes.get("$ref").getReferenceTypes());
    }
}
