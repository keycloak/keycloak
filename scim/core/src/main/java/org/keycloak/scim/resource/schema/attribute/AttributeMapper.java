package org.keycloak.scim.resource.schema.attribute;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;

import org.keycloak.common.util.TriConsumer;
import org.keycloak.models.Model;
import org.keycloak.models.ModelValidationException;
import org.keycloak.util.JsonSerialization;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * <p>An attribute mapper defines how to set an attribute to a {@link Model} and its corresponding {@link ResourceTypeRepresentation}.
 *
 * @see Attribute
 */
public class AttributeMapper<M extends Model, R> {

    private Attribute<M, R> attribute;
    private final TriConsumer<M, String, ?> modelSetter;
    private TriConsumer<M, String, ?> modelRemover;
    private TriConsumer<M, String, ?> modelAdder;
    private TriConsumer<M, String, ?> modelReplacer;
    private final TriConsumer<Attribute<M, R>, R, ?> representationSetter;

    AttributeMapper(TriConsumer<M, String, ?> modelSetter, TriConsumer<Attribute<M, R>, R, ?> representationSetter) {
        this(modelSetter, representationSetter, null, null, null);
    }

    AttributeMapper(TriConsumer<M, String, ?> modelSetter, TriConsumer<Attribute<M, R>, R, ?> representationSetter, TriConsumer<M, String, ?> modelRemover, TriConsumer<M, String, ?> modelAdder, TriConsumer<M, String, ?> modelReplacer) {
        this.modelSetter = modelSetter;
        this.representationSetter = representationSetter;
        this.modelRemover = modelRemover;
        this.modelAdder = modelAdder;
        this.modelReplacer = modelReplacer;
    }

    public void setValue(R representation, Object value) {
        if (representationSetter != null) {
            ((TriConsumer<Attribute<M, R>, R, Object>) representationSetter).accept(attribute, representation, value);
        }
    }

    public void setModelAttribute(M model, Object value) {
        if (modelSetter != null) {
            String name = attribute.getModelAttributeName();
            ((TriConsumer<M, String, Object>) modelSetter).accept(model, name, value);
        }
    }

    public void setValue(M model, JsonNode value) {
        setValue(model, value, (TriConsumer<M, String, Object>) modelSetter);
    }

    public void addValue(M model, JsonNode value) {
        if (modelAdder == null) {
            setValue(model, value);
        } else {
            setValue(model, value, (TriConsumer<M, String, Object>) modelAdder);
        }
    }

    public void removeValue(M model, JsonNode value) {
        if  (modelRemover == null) {
            setValue(model, null);
        } else {
            setValue(model, value, (TriConsumer<M, String, Object>) modelRemover);
        }
    }

    public boolean hasModelReplacer() {
        return modelReplacer != null;
    }

    public void replaceValue(M model, JsonNode value) {
        setValue(model, value, (TriConsumer<M, String, Object>) modelReplacer);
    }

    private void setValue(M model, JsonNode value, TriConsumer<M, String, Object> modelSetter) {
        if (modelSetter == null) {
            return;
        }

        String name = attribute.getModelAttributeName();

        if (name == null) {
            return;
        }

        if (attribute != null && attribute.isMultivalued()) {
            Class<?> complexType = attribute.getComplexType();

            if (complexType == null) {
                if (value == null || value.isNull()) {
                    modelSetter.accept(model, name, null);
                    return;
                }

                Set<String> values;

                if (value.isArray()) {
                    values = value.valueStream().map(AttributeMapper::asMultivaluedString).collect(Collectors.toSet());
                } else {
                    values = Set.of(asMultivaluedString(value));
                }

                modelSetter.accept(model, name, values);
            } else if (value != null) {
                Set<Object> values = new HashSet<>();

                if (value.isArray()) {
                    for (JsonNode v : value) {
                        if (v.isValueNode()) {
                            values.add(v.textValue());
                        } else {
                            values.add(readComplexValue(v, complexType));
                        }
                    }
                } else if (value.isTextual()) {
                    values.add(value.textValue());
                } else if (!value.isNull()) {
                    values.add(readComplexValue(value, complexType));
                }

                modelSetter.accept(model, name, values);
            }
        } else if (value != null && !value.isNull()) {
            modelSetter.accept(model, name, value.asText());
        } else {
            modelSetter.accept(model, name, null);
        }
    }

    private Object readComplexValue(JsonNode value, Class<?> complexType) {
        try {
            return JsonSerialization.readValue(value.toString(), complexType);
        } catch (IOException e) {
            // e.g. "members" with [{"value": {}}], whose id cannot be read as a string
            throw new ModelValidationException("Invalid value for " + attribute.getName());
        }
    }

    void setAttribute(Attribute<M, R> attribute) {
        this.attribute = attribute;
    }

    private static String asMultivaluedString(JsonNode node) {
        if (node.isObject() && node.has("value")) {
            return node.get("value").asText();
        }
        return node.asText();
    }
}
