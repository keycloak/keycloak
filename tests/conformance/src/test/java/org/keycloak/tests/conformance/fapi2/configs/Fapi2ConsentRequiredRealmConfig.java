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


package org.keycloak.tests.conformance.fapi2.configs;

import org.keycloak.testframework.realm.RealmBuilder;
import org.keycloak.testframework.realm.RealmConfig;
import org.keycloak.tests.conformance.fapi2.Fapi2RealmUtil;

/**
 * FAPI 2.0 Security Profile realm for the module in which the user rejects the authorization, so its clients require
 * consent.
 */
public class Fapi2ConsentRequiredRealmConfig implements RealmConfig {

    public static final String REALM = Fapi2RealmUtil.REALM + "-consent-required";

    @Override
    public RealmBuilder configure(RealmBuilder realm) {
        return Fapi2RealmUtil.applyCommon(realm, REALM)
                .update(rep -> rep.getClients().forEach(client -> client.setConsentRequired(true)));
    }
}
