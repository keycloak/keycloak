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

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;

import org.keycloak.connections.jpa.updater.jdbc.MigrationManifestLoader;

import org.junit.Assert;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * Checks that {@code schema/keycloak_jpa_changelog_1_0.xsd}, the reference for the authors of changelogs, describes
 * the format that {@link ChangelogSchema} enforces, and that the changelogs of the server follow it.
 */
public class ChangelogXsdTest {

    private static final String XSD_RESOURCE = "schema/keycloak_jpa_changelog_1_0.xsd";
    private static final String XS = XMLConstants.W3C_XML_SCHEMA_NS_URI;

    /** The attributes of the root element that declare the namespace and the schema, which the XSD does not declare. */
    private static final Set<String> XML_ATTRIBUTES = Set.of("xmlns", "xmlns:xsi", "xsi:schemaLocation");

    @Test
    public void testXsdIsLocatedByTheSchemaLocationOfTheChangelogs() {
        Assert.assertTrue(ChangelogSchema.SCHEMA_LOCATION.endsWith("/" + XSD_RESOURCE.substring("schema/".length())));
        Assert.assertEquals(ChangelogSchema.NAMESPACE, xsd().getDocumentElement().getAttribute("targetNamespace"));
    }

    @Test
    public void testChangelogsOfTheServerAreValid() throws Exception {
        Schema schema = SchemaFactory.newInstance(XS).newSchema(new DOMSource(xsd()));

        List<String> files = new ArrayList<>();
        collectChangelogFiles(MigrationManifestLoader.MASTER_CHANGELOG, files);
        Assert.assertTrue("The master changelog should include change-sets files", files.size() > 50);

        for (String file : files) {
            try (InputStream is = getClass().getClassLoader().getResourceAsStream(file)) {
                Assert.assertNotNull(file, is);
                Document doc = parse(is);
                Assert.assertEquals(file + " must use the namespace of the schema", ChangelogSchema.NAMESPACE,
                        doc.getDocumentElement().getNamespaceURI());
                try {
                    schema.newValidator().validate(new DOMSource(doc));
                } catch (Exception e) {
                    throw new AssertionError(file + " does not conform to " + XSD_RESOURCE + ": " + e.getMessage(), e);
                }
            }
        }
    }

    @Test
    public void testChangelogOfAnotherNamespaceIsRejected() {
        String xml = "<databaseChangeLog xmlns=\"http://www.liquibase.org/xml/ns/dbchangelog\"/>";
        ClassLoader cl = new ClassLoader() {
            @Override
            public InputStream getResourceAsStream(String name) {
                return new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8));
            }
        };
        IllegalArgumentException e = Assert.assertThrows(IllegalArgumentException.class,
                () -> ChangelogXmlParser.parse("test.xml", cl));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains(ChangelogSchema.NAMESPACE));
    }

    @Test
    public void testXsdMatchesChangelogSchema() {
        Document xsd = xsd();
        Element root = child(xsd.getDocumentElement(), "element", "databaseChangeLog");
        compare("databaseChangeLog", ChangelogSchema.CHANGELOG, root, xsd, new HashSet<>());
    }

    private static void compare(String path, ElementSpec spec, Element declaration, Document xsd, Set<String> visited) {
        Element type = typeOf(declaration, xsd);
        // the recursive preconditions (and, or, not) refer to themselves
        if (!visited.add(System.identityHashCode(spec) + "/" + System.identityHashCode(type))) {
            return;
        }

        Set<String> attributes = new TreeSet<>();
        Map<String, Element> children = new java.util.TreeMap<>();
        if (type != null) {
            collect(type, xsd, attributes, children);
        }

        Set<String> expected = new TreeSet<>(spec.attributes());
        expected.removeAll(XML_ATTRIBUTES);
        Assert.assertEquals("Attributes of " + path, expected, attributes);
        Assert.assertEquals("Child elements of " + path, new TreeSet<>(spec.children().keySet()), children.keySet());

        for (Map.Entry<String, ElementSpec> entry : spec.children().entrySet()) {
            compare(path + "/" + entry.getKey(), entry.getValue(), children.get(entry.getKey()), xsd, visited);
        }
    }

    /** The complex type of an element declaration, or {@code null} for an element of a simple type. */
    private static Element typeOf(Element declaration, Document xsd) {
        Element inline = child(declaration, "complexType", null);
        if (inline != null) {
            return inline;
        }
        String type = declaration.getAttribute("type");
        if (type.isEmpty() || type.startsWith("xs:")) {
            return null;
        }
        return child(xsd.getDocumentElement(), "complexType", type);
    }

    /** Collects the attributes and the child element declarations that a complex type, or a part of one, declares. */
    private static void collect(Element node, Document xsd, Set<String> attributes, Map<String, Element> children) {
        for (Element el : elements(node)) {
            switch (el.getLocalName()) {
                case "attribute" -> attributes.add(el.getAttribute("name"));
                case "attributeGroup" -> collect(child(xsd.getDocumentElement(), "attributeGroup", el.getAttribute("ref")),
                        xsd, attributes, children);
                case "element" -> children.put(el.getAttribute("name"), el);
                case "group" -> collect(child(xsd.getDocumentElement(), "group", el.getAttribute("ref")),
                        xsd, attributes, children);
                case "sequence", "choice", "simpleContent", "extension" -> collect(el, xsd, attributes, children);
                default -> {
                    // annotations, unique constraints and simple types declare neither attributes nor elements
                }
            }
        }
    }

    private static List<Element> elements(Element parent) {
        List<Element> result = new ArrayList<>();
        NodeList nodes = parent.getChildNodes();
        for (int i = 0; i < nodes.getLength(); i++) {
            if (nodes.item(i).getNodeType() == Node.ELEMENT_NODE) {
                result.add((Element) nodes.item(i));
            }
        }
        return result;
    }

    /** The child with the local name and, when given, the {@code name} attribute. */
    private static Element child(Element parent, String localName, String name) {
        for (Element el : elements(parent)) {
            if (localName.equals(el.getLocalName()) && (name == null || name.equals(el.getAttribute("name")))) {
                return el;
            }
        }
        return null;
    }

    private static void collectChangelogFiles(String file, List<String> files) {
        if (files.contains(file)) {
            return;
        }
        files.add(file);
        try (InputStream is = ChangelogXsdTest.class.getClassLoader().getResourceAsStream(file)) {
            Assert.assertNotNull(file, is);
            Document doc = parse(is);
            NodeList includes = doc.getElementsByTagNameNS(ChangelogSchema.NAMESPACE, "include");
            for (int i = 0; i < includes.getLength(); i++) {
                collectChangelogFiles(((Element) includes.item(i)).getAttribute("file"), files);
            }
        } catch (java.io.IOException e) {
            throw new AssertionError(file, e);
        }
    }

    private static Document xsd() {
        try (InputStream is = ChangelogXsdTest.class.getClassLoader().getResourceAsStream(XSD_RESOURCE)) {
            Assert.assertNotNull(XSD_RESOURCE, is);
            return parse(is);
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    private static Document parse(InputStream is) {
        try {
            DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
            dbf.setNamespaceAware(true);
            dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            return dbf.newDocumentBuilder().parse(is);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }
}
