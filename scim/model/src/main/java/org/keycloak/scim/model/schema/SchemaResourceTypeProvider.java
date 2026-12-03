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

        schemas.filter(providerFactory -> !(providerFactory instanceof SchemaResourceTypeProviderFactory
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
                        Attribute p = new Attribute();
                        p.setName(topName);
                        p.setType("complex");
                        p.setMultiValued(attribute.isMultivalued());
                        p.setMutability("readWrite");
                        p.setCaseExact(false);
                        p.setRequired(false);
                        p.setUniqueness("none");

                        if (!modelSchema.isCore()) {
                            addToExtensionSchema(parentName, p);
                        }

                        return p;
                    });

                    Attribute subAttr = new Attribute();
                    subAttr.setName(subName);
                    subAttr.setType(attribute.getType());
                    subAttr.setMultiValued(false);
                    subAttr.setReturned(attribute.getReturned());
                    subAttr.setMutability(attribute.isImmutable() ? "immutable" : "readWrite");
                    subAttr.setCaseExact(attribute.isCaseExact());
                    subAttr.setUniqueness(attribute.getUniqueness());

                    List<Attribute> subAttributes = parent.getSubAttributes();
                    if (subAttributes == null) {
                        subAttributes = new ArrayList<>();
                        parent.setSubAttributes(subAttributes);
                    }
                    subAttributes.add(subAttr);
                } else if (modelSchema.isCore()) {
                    // Core schema sub-attribute (e.g., "name.givenName" → parent "name", sub "givenName")
                    Attribute parent = topLevelAttributes.computeIfAbsent(parentName, k -> {
                        Attribute p = new Attribute();
                        p.setName(k);
                        p.setType("complex");
                        p.setMultiValued(attribute.isMultivalued());
                        p.setMutability(attribute.isImmutable() ? "immutable" : "readWrite");
                        p.setRequired(attribute.isRequired());
                        p.setCaseExact(attribute.isCaseExact());
                        p.setUniqueness(attribute.getUniqueness());
                        return p;
                    });

                    Attribute subAttr = new Attribute();
                    subAttr.setName(relativeName);
                    subAttr.setType(attribute.getType());
                    subAttr.setMultiValued(false);
                    subAttr.setReturned(attribute.getReturned());
                    subAttr.setMutability(attribute.isImmutable() ? "immutable" : "readWrite");
                    subAttr.setRequired(attribute.isRequired());
                    subAttr.setCaseExact(attribute.isCaseExact());
                    subAttr.setUniqueness(attribute.getUniqueness());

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

    static Attribute createTopLevelAttribute(org.keycloak.scim.resource.schema.attribute.Attribute<?, ?> attribute, String name) {
        Attribute attr = new Attribute();

        attr.setName(name);
        attr.setType(attribute.getType());
        attr.setMultiValued(attribute.isMultivalued());
        attr.setReturned(attribute.getReturned());
        attr.setMutability(attribute.isImmutable() ? "immutable" : "readWrite");
        attr.setRequired(attribute.isRequired());
        attr.setCaseExact(attribute.isCaseExact());
        attr.setUniqueness(attribute.getUniqueness());

        if ("complex".equals(attribute.getType()) && attribute.getComplexType() != null
                && MultiValuedAttribute.class.isAssignableFrom(attribute.getComplexType())) {
            attr.setSubAttributes(createMultiValuedSubAttributes(attribute.getComplexType()));
        }

        return attr;
    }

    /**
     * Sub-attributes of a multi-valued complex attribute backed by {@link MultiValuedAttribute}
     * (e.g. {@code User.emails}, {@code User.groups}, {@code Group.members}), as defined by RFC 7643, Section 2.4.
     *
     * <p>Only {@code value} is consumed on writes. {@code display}, {@code type}, {@code primary} and {@code $ref}
     * are derived by the server when a resource is read and any submitted value is ignored, so they are
     * advertised as {@code readOnly}. For group memberships ({@code User.groups}, {@code Group.members}) the
     * {@code value} is required and {@code immutable}: entries are added or removed as a whole, never edited.
     */
    private static List<Attribute> createMultiValuedSubAttributes(Class<?> complexType) {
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

    private static Attribute createSubAttribute(String name, String type, String mutability, boolean required) {
        Attribute subAttr = new Attribute();

        subAttr.setName(name);
        subAttr.setType(type);
        subAttr.setMultiValued(false);
        subAttr.setRequired(required);
        subAttr.setCaseExact(false);
        subAttr.setMutability(mutability);
        subAttr.setReturned("default");
        subAttr.setUniqueness("none");

        return subAttr;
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
