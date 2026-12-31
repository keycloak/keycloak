/*
 * Copyright 2025 Red Hat, Inc. and/or its affiliates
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
package org.keycloak.broker.provider;
import java.util.List;

import org.keycloak.models.IdentityProviderModel;
import org.keycloak.protocol.oidc.JWTAuthorizationGrantValidationContext;
import org.keycloak.representations.JsonWebToken;

public interface JWTAuthorizationGrantProvider <C extends IdentityProviderModel> extends IdentityProvider<C> {

    BrokeredIdentityContext validateAuthorizationGrantAssertion(JWTAuthorizationGrantValidationContext assertion) throws IdentityBrokerException;

    int getAllowedClockSkew();

    boolean isAssertionReuseAllowed();

    /**
     * @return name of the claim used as the unique assertion identifier when assertion reuse is not allowed
     */
    default String getAssertionIdClaim() {
        return JsonWebToken.JTI;
    }

    /**
     * @return list of allowed audience values. JWT assertion is considered valid if it's audience is one of the audiences returned from this method
     */
    List<String> getAllowedAudienceForJWTGrant();

    int getMaxAllowedExpiration();

    String getAssertionSignatureAlg();

    boolean isLimitAccessTokenExpiration();
}
