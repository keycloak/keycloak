/*
 * Copyright 2026 Red Hat, Inc. and/or its affiliates
 * and other contributors as indicated by the @author tags.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.keycloak.connections.jpa.updater.jdbc.xml;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;

/**
 * The attributes and child elements of a changelog element that are supported.
 * <p>
 * The changelog format is inspired by the Liquibase XML format, and Liquibase attributes and elements that are not
 * implemented would otherwise be ignored without notice, so that a change-set does something different than it says.
 * Anything not declared is rejected instead. See {@link ChangelogSchema} for the declarations, which
 * {@code schema/keycloak_jpa_changelog_1_0.xsd} documents for the authors of changelogs.
 */
final class ElementSpec {

    private final Set<String> attributes;
    private final Map<String, ElementSpec> children = new LinkedHashMap<>();

    private ElementSpec(String... attributes) {
        this.attributes = Set.of(attributes);
    }

    /** Creates a specification of an element that supports the given attributes and, so far, no child elements. */
    static ElementSpec of(String... attributes) {
        return new ElementSpec(attributes);
    }

    /** Declares a supported child element. */
    ElementSpec child(String name, ElementSpec spec) {
        children.put(name, spec);
        return this;
    }

    /** Declares the child elements that the other specification has declared by now. */
    ElementSpec childrenOf(ElementSpec other) {
        children.putAll(other.children);
        return this;
    }

    /** The names of the supported attributes. */
    Set<String> attributes() {
        return attributes;
    }

    /** The supported child elements by name. */
    Map<String, ElementSpec> children() {
        return children;
    }

    /** Rejects attributes and child elements that are not supported, in the element and in all its descendants. */
    void validate(Element element) {
        NamedNodeMap present = element.getAttributes();
        for (int i = 0; i < present.getLength(); i++) {
            String name = present.item(i).getNodeName();
            if (!attributes.contains(name)) {
                throw new IllegalArgumentException("Unsupported attribute '" + name + "' on " + describe(element)
                        + "; supported attributes: " + list(attributes));
            }
        }
        for (Element child : ChangelogSqlGenerator.getChildren(element, null)) {
            ElementSpec spec = children.get(child.getTagName());
            if (spec == null) {
                throw new IllegalArgumentException("Unsupported element <" + child.getTagName() + "> in "
                        + describe(element) + "; supported elements: " + list(children.keySet()));
            }
            spec.validate(child);
        }
    }

    private static String describe(Element element) {
        String id = element.getAttribute("id");
        return "<" + element.getTagName() + (id.isEmpty() ? "" : " id=\"" + id + "\"") + ">";
    }

    private static String list(Set<String> names) {
        return names.isEmpty() ? "none" : String.join(", ", new TreeSet<>(names));
    }
}
