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

package org.keycloak.broker.saml.mappers;

import javax.xml.datatype.DatatypeFactory;

import org.keycloak.broker.provider.BrokeredIdentityContext;
import org.keycloak.broker.saml.SAMLEndpoint;
import org.keycloak.dom.saml.v2.assertion.AssertionType;
import org.keycloak.dom.saml.v2.assertion.AttributeStatementType;
import org.keycloak.dom.saml.v2.assertion.AttributeType;
import org.keycloak.dom.saml.v2.assertion.NameIDType;
import org.keycloak.dom.saml.v2.assertion.SubjectType;
import org.keycloak.models.IdentityProviderMapperModel;
import org.keycloak.models.IdentityProviderModel;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class UsernameTemplateMapperTest {

    @Test
    public void nameIdAndAttributeWithBackslashesAndDollarSignsAreUsedLiterally() throws Exception {
        assertEquals("E\\M\\P\\-1001.$9", map("E\\M\\P\\-1001", "$9"));
        assertEquals("$1.trailing\\", map("$1", "trailing\\"));
    }

    private String map(String nameId, String attributeValue) throws Exception {
        IdentityProviderModel idpConfig = new IdentityProviderModel();
        idpConfig.setAlias("test");
        idpConfig.setEnabled(true);

        BrokeredIdentityContext context = new BrokeredIdentityContext("id", idpConfig);

        AssertionType assertion = new AssertionType("assertion-id",
                DatatypeFactory.newInstance().newXMLGregorianCalendar());
        SubjectType subject = new SubjectType();
        SubjectType.STSubType subType = new SubjectType.STSubType();
        NameIDType nameIDType = new NameIDType();
        nameIDType.setValue(nameId);
        subType.addBaseID(nameIDType);
        subject.setSubType(subType);
        assertion.setSubject(subject);

        AttributeType attribute = new AttributeType("employee_id");
        attribute.addAttributeValue(attributeValue);
        AttributeStatementType statement = new AttributeStatementType();
        statement.addAttribute(new AttributeStatementType.ASTChoiceType(attribute));
        assertion.addStatement(statement);

        context.getContextData().put(SAMLEndpoint.SAML_ASSERTION, assertion);

        IdentityProviderMapperModel mapperModel = new IdentityProviderMapperModel();
        mapperModel.setConfig(new java.util.HashMap<>());
        mapperModel.getConfig().put(UsernameTemplateMapper.TEMPLATE, "${NAMEID}.${ATTRIBUTE.employee_id}");
        mapperModel.getConfig().put(UsernameTemplateMapper.TARGET, "LOCAL");

        new UsernameTemplateMapper().preprocessFederatedIdentity(null, null, mapperModel, context);
        return context.getModelUsername();
    }
}
