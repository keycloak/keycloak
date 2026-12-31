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
package org.keycloak.broker.saml;

import org.keycloak.dom.saml.v2.assertion.AssertionType;
import org.keycloak.dom.saml.v2.assertion.AttributeStatementType;
import org.keycloak.dom.saml.v2.assertion.AttributeType;
import org.keycloak.dom.saml.v2.assertion.NameIDType;
import org.keycloak.saml.processing.core.saml.v2.util.AssertionUtil;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class SAMLEndpointTest {

    @Test
    public void firstNilAttributeValueIsReturnedAsNull() {
        AssertionType assertion = createAssertion();
        addAttribute(assertion, null);
        addAttribute(assertion, "later value");

        assertNull(SAMLEndpoint.getFirstMatchingAttributeValue(assertion, attribute -> true));
    }

    @Test
    public void firstNilValueInMultiValuedAttributeIsReturnedAsNull() {
        AssertionType assertion = createAssertion();
        addAttribute(assertion, null, "later value");

        assertNull(SAMLEndpoint.getFirstMatchingAttributeValue(assertion, attribute -> true));
    }

    @Test
    public void firstAttributeValueIsReturned() {
        AssertionType assertion = createAssertion();
        addAttribute(assertion, "first value");
        addAttribute(assertion, "later value");

        assertEquals("first value", SAMLEndpoint.getFirstMatchingAttributeValue(assertion, attribute -> true));
    }

    @Test
    public void noMatchingAttributeReturnsNull() {
        AssertionType assertion = createAssertion();
        addAttribute(assertion, "value");

        assertNull(SAMLEndpoint.getFirstMatchingAttributeValue(assertion, attribute -> false));
    }

    private static AssertionType createAssertion() {
        return AssertionUtil.createAssertion("assertionId", NameIDType.deserializeFromString("nameIDType"));
    }

    private static void addAttribute(AssertionType assertion, Object... values) {
        AttributeStatementType statement = assertion.getAttributeStatements().stream().findFirst()
                .orElseGet(() -> {
                    AttributeStatementType newStatement = new AttributeStatementType();
                    assertion.addStatement(newStatement);
                    return newStatement;
                });
        AttributeType attribute = new AttributeType("attributeName");
        for (Object value : values) {
            attribute.addAttributeValue(value);
        }
        statement.addAttribute(new AttributeStatementType.ASTChoiceType(attribute));
    }
}
