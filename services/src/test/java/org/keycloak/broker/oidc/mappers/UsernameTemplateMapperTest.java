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

package org.keycloak.broker.oidc.mappers;

import org.keycloak.broker.oidc.KeycloakOIDCIdentityProvider;
import org.keycloak.broker.provider.BrokeredIdentityContext;
import org.keycloak.models.IdentityProviderMapperModel;
import org.keycloak.models.IdentityProviderModel;
import org.keycloak.representations.JsonWebToken;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class UsernameTemplateMapperTest {

    @Test
    public void claimValueWithBackslashesAndDollarSignsIsUsedLiterally() {
        assertEquals("E\\M\\P\\-1001", mapClaim("E\\M\\P\\-1001"));
        assertEquals("$1", mapClaim("$1"));
        assertEquals("trailing\\", mapClaim("trailing\\"));
        assertEquals("$9", mapClaim("$9"));
    }

    private String mapClaim(String claimValue) {
        IdentityProviderModel idpConfig = new IdentityProviderModel();
        idpConfig.setAlias("test");
        idpConfig.setEnabled(true);

        BrokeredIdentityContext context = new BrokeredIdentityContext("id", idpConfig);
        JsonWebToken token = new JsonWebToken();
        token.setOtherClaims("employee_id", claimValue);
        context.getContextData().put(KeycloakOIDCIdentityProvider.VALIDATED_ACCESS_TOKEN, token);

        IdentityProviderMapperModel mapperModel = new IdentityProviderMapperModel();
        mapperModel.setConfig(new java.util.HashMap<>());
        mapperModel.getConfig().put(UsernameTemplateMapper.TEMPLATE, "${CLAIM.employee_id}");
        mapperModel.getConfig().put(org.keycloak.broker.saml.mappers.UsernameTemplateMapper.TARGET, "LOCAL");

        new UsernameTemplateMapper().preprocessFederatedIdentity(null, null, mapperModel, context);
        return context.getModelUsername();
    }
}
