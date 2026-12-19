package org.keycloak.scim.model.schema;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;

import org.keycloak.models.KeycloakSession;
import org.keycloak.models.ModelException;
import org.keycloak.provider.ProviderFactory;
import org.keycloak.scim.model.config.ServiceProviderConfigResourceTypeProvider;
import org.keycloak.scim.model.resourcetype.ResourceTypeProviderFactory;
import org.keycloak.scim.protocol.ForbiddenException;
import org.keycloak.scim.resource.Scim;
import org.keycloak.scim.resource.ScimOrganizationContext;
import org.keycloak.scim.resource.common.MultiValuedAttribute;
import org.keycloak.scim.resource.group.Member;
import org.keycloak.scim.resource.schema.ModelSchema;
import org.keycloak.scim.resource.schema.Schema;
import org.keycloak.scim.resource.schema.Schema.Attribute;
import org.keycloak.scim.resource.spi.ScimResourceTypeProvider;
import org.keycloak.scim.resource.spi.SearchOptions;
import org.keycloak.scim.resource.user.GroupMembership;
import org.keycloak.utils.StringUtil;

import static org.keycloak.scim.resource.Scim.hasDiscoveryEndpointPermission;

/**
 * Provider for SCIM Schema resources. This provider exposes the supported SCIM schemas
 * for discovery by SCIM clients via the /Schemas endpoint.
 * <p>
 * Schemas are read-only resources that describe the structure of SCIM resources.
 * This implementation supports:
 * - Built-in core schemas (User, Group)
 * - Built-in extension schemas (EnterpriseUser)
 * - Custom extension schemas based on user profile configuration (future)
 */
public class SchemaResourceTypeProvider implements ScimResourceTypeProvider<Schema> {

    private final Map<String, Schema> schemas = new HashMap<>();
    private final KeycloakSession session;

    public SchemaResourceTypeProvider(KeycloakSession session) {
        this.session = session;
        initializeSchemas();
    }

    private void initializeSchemas() {
        Stream<ProviderFactory> schemas = session.getKeycloakSessionFactory().getProviderFactoriesStream(ScimResourceTypeProvider.class);

        schemas.filter(providerFactory -> ScimOrganizationContext.isAvailable(session, providerFactory.getId()))
                .filter(providerFactory -> !(providerFactory instanceof SchemaResourceTypeProviderFactory
                        || providerFactory instanceof ResourceTypeProviderFactory
                        || providerFactory instanceof ServiceProviderConfigResourceTypeProvider)
                ).flatMap((Function<ProviderFactory, Stream<ModelSchema>>) factory -> {
                    ScimResourceTypeProvider provider = session.getProvider(ScimResourceTypeProvider.class, factory.getId());
                    return provider.getSchemas().stream();
                }).forEach(this::buildSchema);
    }

    private void buildSchema(ModelSchema<?, ?> modelSchema) {
        Schema rep = new Schema();
        rep.setId(modelSchema.getId());
        rep.setName(modelSchema.getName());
        rep.setDescription(modelSchema.getDescription());

        // Collect top-level attributes, nesting sub-attributes under their parent
        Map<String, Attribute> topLevelAttributes = new HashMap<>();

        for (org.keycloak.scim.resource.schema.attribute.Attribute<?, ?> attribute : modelSchema.getAttributes().values()) {
            String name = attribute.getName();

            if (name.startsWith("meta.")) {
                continue;
            }

            // extensions attributes should be set in a top-level attribute with the schema name as the name
            String parentName = modelSchema.isCore() ? attribute.getParentName() : attribute.getSchema();

            if (parentName != null && !parentName.equals(name)) {
                // This is a sub-attribute — strip the parent prefix to get the relative path
                String relativeName = name.substring(parentName.length() + 1);

                if (relativeName.indexOf('.') != -1) {
                    // Nested complex sub-attribute (e.g., "manager.value" → top-level "manager", sub "value")
                    String topName = relativeName.substring(0, relativeName.indexOf('.'));
                    String subName = relativeName.substring(relativeName.indexOf('.') + 1);

                    String cacheKey = modelSchema.isCore() ? topName : parentName + ":" + topName;

                    Attribute parent = topLevelAttributes.computeIfAbsent(cacheKey, k -> {
                        Attribute p = createAttribute(topName, "complex", attribute.isMultivalued());
                        p.setMutability("readWrite");
                        p.setCaseExact(false);
                        p.setRequired(false);
                        p.setUniqueness("none");

                        if (!modelSchema.isCore()) {
                            addToExtensionSchema(parentName, p);
                        }

                        return p;
                    });

                    Attribute subAttr = createAttribute(attribute, subName, false, null);

                    List<Attribute> subAttributes = parent.getSubAttributes();
                    if (subAttributes == null) {
                        subAttributes = new ArrayList<>();
                        parent.setSubAttributes(subAttributes);
                    }
                    subAttributes.add(subAttr);
                } else if (modelSchema.isCore()) {
                    // Core schema sub-attribute (e.g., "name.givenName" → parent "name", sub "givenName")
                    Attribute parent = topLevelAttributes.computeIfAbsent(parentName, k -> {
                        Attribute p = createAttribute(k, "complex", attribute.isMultivalued());
                        p.setMutability(attribute.isImmutable() ? "immutable" : "readWrite");
                        p.setRequired(attribute.isRequired());
                        p.setCaseExact(attribute.isCaseExact());
                        p.setUniqueness(attribute.getUniqueness());
                        return p;
                    });

                    Attribute subAttr = createAttribute(attribute, relativeName, false, attribute.isRequired());

                    List<Attribute> subAttributes = parent.getSubAttributes();
                    if (subAttributes == null) {
                        subAttributes = new ArrayList<>();
                        parent.setSubAttributes(subAttributes);
                    }
                    subAttributes.add(subAttr);
                } else {
                    String cacheKey = parentName + ":" + relativeName;
                    topLevelAttributes.computeIfAbsent(cacheKey, k -> {
                        Attribute attr = createTopLevelAttribute(attribute, relativeName);
                        addToExtensionSchema(parentName, attr);
                        return attr;
                    });
                }
            } else {
                // Top-level attribute — only add if not already created as a parent
                topLevelAttributes.computeIfAbsent(name, k -> createTopLevelAttribute(attribute, k));
            }
        }

        rep.setAttributes(List.copyOf(topLevelAttributes.values()));

        List<Attribute> attributes = rep.getAttributes();

        if (!modelSchema.isInternal() && !attributes.isEmpty()) {
            schemas.put(modelSchema.getId(), rep);
        }
    }

    private void addToExtensionSchema(String schemaName, Attribute attr) {
        schemas.computeIfAbsent(schemaName, n -> {
            Schema schema = new Schema();
            schema.setName(n);
            schema.setId(n);
            schema.setAttributes(new ArrayList<>());
            return schema;
        }).getAttributes().add(attr);
    }

    private Attribute createTopLevelAttribute(org.keycloak.scim.resource.schema.attribute.Attribute<?, ?> attribute, String name) {
        Attribute attr = createAttribute(attribute, name, attribute.isMultivalued(), attribute.isRequired());

        if ("complex".equals(attribute.getType()) && attribute.getComplexType() != null
                && MultiValuedAttribute.class.isAssignableFrom(attribute.getComplexType())) {
            attr.setSubAttributes(createMultiValuedSubAttributes(attribute.getComplexType()));
        }

        return attr;
    }

    private List<Attribute> createMultiValuedSubAttributes(Class<?> complexType) {
        boolean membership = GroupMembership.class.isAssignableFrom(complexType) || Member.class.isAssignableFrom(complexType);
        List<Attribute> subAttributes = new ArrayList<>();

        subAttributes.add(createSubAttribute("value", "string", membership ? "immutable" : "readWrite", membership));
        subAttributes.add(createSubAttribute("display", "string", "readOnly", false));
        subAttributes.add(createSubAttribute("type", "string", "readOnly", false));
        subAttributes.add(createSubAttribute("primary", "boolean", "readOnly", false));

        Attribute ref = createSubAttribute("$ref", "reference", "readOnly", false);

        if (GroupMembership.class.isAssignableFrom(complexType)) {
            ref.setReferenceTypes(List.of("Group"));
        } else if (Member.class.isAssignableFrom(complexType)) {
            // only users can be members of a group
            ref.setReferenceTypes(List.of("User"));
        }

        subAttributes.add(ref);

        return subAttributes;
    }

    private Attribute createSubAttribute(String name, String type, String mutability, Boolean required) {
        Attribute subAttr = createAttribute(name, type, false);
        subAttr.setRequired(required);
        subAttr.setCaseExact(false);
        subAttr.setMutability(mutability);
        subAttr.setReturned("default");
        subAttr.setUniqueness("none");

        return subAttr;
    }

    private Attribute createAttribute(org.keycloak.scim.resource.schema.attribute.Attribute<?, ?> modelAttribute, String name,
                                      boolean multiValued, Boolean required) {
        Attribute attribute = createAttribute(name, modelAttribute.getType(), multiValued);

        attribute.setReturned(modelAttribute.getReturned());
        attribute.setMutability(modelAttribute.isImmutable() ? "immutable" : "readWrite");
        attribute.setRequired(required);
        attribute.setCaseExact(modelAttribute.isCaseExact());
        attribute.setUniqueness(modelAttribute.getUniqueness());

        return attribute;
    }

    private Attribute createAttribute(String name, String type, boolean multiValued) {
        Attribute attribute = new Attribute();

        attribute.setName(name);
        attribute.setType(type);
        attribute.setMultiValued(multiValued);

        return attribute;
    }

    @Override
    public Schema get(String id) {
        if (!hasDiscoveryEndpointPermission(session)) {
            throw new ForbiddenException();
        }
        return schemas.get(id);
    }

    @Override
    public Stream<Schema> getAll(SearchOptions searchRequest) {
        if (hasDiscoveryEndpointPermission(session) && (searchRequest == null || StringUtil.isBlank(searchRequest.getFilter()))) {
            // Per RFC 7644 Section 4, /Schemas is a discovery endpoint that SHALL return all schemas.
            // Filtering, sorting, and pagination are not supported for discovery endpoints.
            // The searchRequest parameter is ignored.
            return schemas.values().stream();
        }

        throw new ForbiddenException();
    }

    @Override
    public Long count(SearchOptions searchRequest, int resourceSize) {
        return (long) resourceSize;
    }

    @Override
    public Schema create(Schema resource) {
        throw new ModelException("Schemas are read-only and cannot be created");
    }

    @Override
    public Schema update(Schema resource) {
        throw new ModelException("Schemas are read-only and cannot be updated");
    }

    @Override
    public boolean delete(String id) {
        throw new ModelException("Schemas are read-only and cannot be deleted");
    }

    @Override
    public String getSchema() {
        return Scim.SCHEMA_CORE_SCHEMA;
    }

    @Override
    public Class<Schema> getResourceType() {
        return Schema.class;
    }

    @Override
    public void close() {
        // No resources to close
    }
}
