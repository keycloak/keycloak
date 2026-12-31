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

package org.keycloak.testframework.conformance;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.List;

import org.keycloak.common.crypto.CryptoIntegration;
import org.keycloak.testframework.conformance.annotations.InjectConformanceResourceServer;
import org.keycloak.testframework.https.ManagedCertificates;
import org.keycloak.testframework.injection.DependenciesBuilder;
import org.keycloak.testframework.injection.Dependency;
import org.keycloak.testframework.injection.InstanceContext;
import org.keycloak.testframework.injection.RequestedInstance;
import org.keycloak.testframework.injection.Supplier;
import org.keycloak.testframework.server.KeycloakUrls;

import org.apache.http.client.HttpClient;
import org.testcontainers.Testcontainers;

/**
 * Starts the {@link ConformanceResourceServer} with the TLS key and certificate of the Keycloak server, as the suite
 * reaches both on the same host, and has it introspect the access tokens at the Keycloak server.
 */
public class ConformanceResourceServerSupplier
        implements Supplier<ConformanceResourceServer, InjectConformanceResourceServer> {

    @Override
    public List<Dependency> getDependencies(
            RequestedInstance<ConformanceResourceServer, InjectConformanceResourceServer> instanceContext) {
        return DependenciesBuilder.create(ManagedCertificates.class)
                .add(KeycloakUrls.class)
                .add(HttpClient.class)
                .build();
    }

    @Override
    public ConformanceResourceServer getValue(
            InstanceContext<ConformanceResourceServer, InjectConformanceResourceServer> instanceContext) {
        ManagedCertificates certificates = instanceContext.getDependency(ManagedCertificates.class);
        if (!certificates.isTlsEnabled()) {
            throw new IllegalStateException("The conformance resource server requires TLS to be enabled");
        }
        KeycloakUrls keycloakUrls = instanceContext.getDependency(KeycloakUrls.class);
        HttpClient httpClient = instanceContext.getDependency(HttpClient.class);

        char[] keyStorePassword = certificates.getServerKeyStorePassword().toCharArray();
        ConformanceResourceServer resourceServer = new ConformanceResourceServer(
                serverKeyStore(certificates, keyStorePassword), keyStorePassword,
                new KeycloakTokenIntrospector(httpClient, keycloakUrls.getBase()));
        // So the suite containers reach the resource server on the Docker host
        Testcontainers.exposeHostPorts(resourceServer.getPort());
        return resourceServer;
    }

    @Override
    public void close(InstanceContext<ConformanceResourceServer, InjectConformanceResourceServer> instanceContext) {
        instanceContext.getValue().close();
    }

    @Override
    public boolean compatible(InstanceContext<ConformanceResourceServer, InjectConformanceResourceServer> a,
            RequestedInstance<ConformanceResourceServer, InjectConformanceResourceServer> b) {
        return true;
    }

    private static KeyStore serverKeyStore(ManagedCertificates certificates, char[] password) {
        try (InputStream input = Files.newInputStream(Path.of(certificates.getServerKeyStorePath()))) {
            KeyStore keyStore = CryptoIntegration.getProvider().getKeyStore(certificates.getKeystoreFormat());
            keyStore.load(input, password);
            return keyStore;
        } catch (Exception e) {
            throw new RuntimeException("Failed to load the TLS keystore of the conformance resource server", e);
        }
    }
}
