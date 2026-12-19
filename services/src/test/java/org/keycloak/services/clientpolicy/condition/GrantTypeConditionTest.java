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
package org.keycloak.services.clientpolicy.condition;

import java.util.List;

import jakarta.ws.rs.core.MultivaluedHashMap;

import org.keycloak.OAuth2Constants;
import org.keycloak.services.clientpolicy.ClientPolicyException;
import org.keycloak.services.clientpolicy.ClientPolicyVote;
import org.keycloak.services.clientpolicy.context.PreTokenRequestContext;
import org.keycloak.services.clientpolicy.context.TokenRequestContext;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

public class GrantTypeConditionTest {

    @Test
    public void authorizationCodeGrantMatchesCodeExchangeEvents() throws ClientPolicyException {
        GrantTypeCondition condition = conditionWithGrantTypes(List.of(OAuth2Constants.AUTHORIZATION_CODE));

        Assertions.assertEquals(ClientPolicyVote.YES,
                condition.applyPolicy(new PreTokenRequestContext(null, new MultivaluedHashMap<>())));
        Assertions.assertEquals(ClientPolicyVote.YES,
                condition.applyPolicy(new TokenRequestContext(new MultivaluedHashMap<>(), null)));
    }

    @Test
    public void otherGrantDoesNotMatchCodeExchangeEvents() throws ClientPolicyException {
        GrantTypeCondition condition = conditionWithGrantTypes(List.of(OAuth2Constants.CLIENT_CREDENTIALS));

        Assertions.assertEquals(ClientPolicyVote.NO,
                condition.applyPolicy(new PreTokenRequestContext(null, new MultivaluedHashMap<>())));
        Assertions.assertEquals(ClientPolicyVote.NO,
                condition.applyPolicy(new TokenRequestContext(new MultivaluedHashMap<>(), null)));
    }

    private GrantTypeCondition conditionWithGrantTypes(List<String> grantTypes) {
        GrantTypeCondition condition = new GrantTypeCondition(null);
        GrantTypeCondition.Configuration config = new GrantTypeCondition.Configuration();
        config.setGrantTypes(grantTypes);
        condition.setupConfiguration(config);
        return condition;
    }
}
