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
package org.keycloak.services.resources;

import java.lang.reflect.Proxy;
import java.net.URI;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.util.stream.Stream;

import jakarta.ws.rs.core.UriBuilder;
import jakarta.ws.rs.core.UriInfo;

import org.keycloak.common.crypto.CryptoIntegration;
import org.keycloak.common.crypto.CryptoProvider;
import org.keycloak.crypto.KeyStatus;
import org.keycloak.crypto.KeyWrapper;
import org.keycloak.models.KeyManager;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.representations.idm.PublishedRealmRepresentation;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

public class PublicRealmResourceTest {

    @BeforeAll
    public static void beforeAll() {
        CryptoIntegration.init(CryptoProvider.class.getClassLoader());
    }

    @Test
    public void realmRepWithoutRsaKeyDoesNotGenerateFallbackKey() {
        // An ES256-only realm has no RS256 key; the read-only public metadata
        // must not trigger fallback key generation via getActiveRsaKey().
        PublishedRealmRepresentation rep = PublicRealmResource.realmRep(session(Stream::empty), realm(), uriInfo());
        assertNull(rep.getPublicKeyPem());
    }

    @Test
    public void realmRepIgnoresPassiveRsaKey() throws Exception {
        KeyWrapper passive = rsaKey(KeyStatus.PASSIVE);
        PublishedRealmRepresentation rep = PublicRealmResource.realmRep(session(() -> Stream.of(passive)), realm(), uriInfo());
        assertNull(rep.getPublicKeyPem());
    }

    @Test
    public void realmRepPublishesExistingActiveRsaKey() throws Exception {
        KeyWrapper active = rsaKey(KeyStatus.ACTIVE);
        PublishedRealmRepresentation rep = PublicRealmResource.realmRep(session(() -> Stream.of(active)), realm(), uriInfo());
        assertNotNull(rep.getPublicKeyPem());
    }

    private static KeyWrapper rsaKey(KeyStatus status) throws Exception {
        PublicKey publicKey = KeyPairGenerator.getInstance("RSA").generateKeyPair().getPublic();
        KeyWrapper key = new KeyWrapper();
        key.setStatus(status);
        key.setPublicKey(publicKey);
        return key;
    }

    private interface KeyStreamSupplier {
        Stream<KeyWrapper> get();
    }

    private static KeycloakSession session(KeyStreamSupplier keys) {
        KeyManager keyManager = (KeyManager) Proxy.newProxyInstance(
                PublicRealmResourceTest.class.getClassLoader(), new Class<?>[]{KeyManager.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getKeysStream")) {
                        return keys.get();
                    }
                    if (method.getName().equals("getActiveRsaKey") || method.getName().equals("getActiveKey")) {
                        throw new AssertionError(method.getName() + " must not be called: it generates a fallback key");
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
        return (KeycloakSession) Proxy.newProxyInstance(
                PublicRealmResourceTest.class.getClassLoader(), new Class<?>[]{KeycloakSession.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("keys")) {
                        return keyManager;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private static RealmModel realm() {
        return (RealmModel) Proxy.newProxyInstance(
                PublicRealmResourceTest.class.getClassLoader(), new Class<?>[]{RealmModel.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> "test";
                    case "getNotBefore" -> 0;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static UriInfo uriInfo() {
        URI baseUri = URI.create("https://localhost:8080/");
        return (UriInfo) Proxy.newProxyInstance(
                PublicRealmResourceTest.class.getClassLoader(), new Class<?>[]{UriInfo.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getBaseUri" -> baseUri;
                    case "getBaseUriBuilder" -> UriBuilder.fromUri(baseUri);
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }
}
