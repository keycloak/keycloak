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
package org.keycloak.operator.controllers;

import java.util.HashMap;
import java.util.Map;

import io.fabric8.kubernetes.api.model.KubernetesResourceList;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.dsl.MixedOperation;
import io.fabric8.kubernetes.client.dsl.NamespaceableResource;
import io.fabric8.kubernetes.client.dsl.NonNamespaceOperation;
import io.fabric8.kubernetes.client.dsl.Resource;
import io.fabric8.kubernetes.client.utils.KubernetesSerialization;
import org.mockito.Mockito;

/**
 * A minimal in-memory stand-in for the Secret operations used by the operator, for a single namespace.
 */
public class FakeSecretClient {

    public final Map<String, Secret> secrets = new HashMap<>();
    public int writes;
    public final KubernetesClient client = Mockito.mock(KubernetesClient.class);

    @SuppressWarnings("unchecked")
    public FakeSecretClient(String namespace) {
        Mockito.when(client.getKubernetesSerialization()).thenReturn(new KubernetesSerialization());
        MixedOperation<Secret, KubernetesResourceList<Secret>, Resource<Secret>> mixed = Mockito.mock(MixedOperation.class);
        NonNamespaceOperation<Secret, KubernetesResourceList<Secret>, Resource<Secret>> namespaced = Mockito.mock(NonNamespaceOperation.class);
        Mockito.when(client.resources(Secret.class)).thenReturn(mixed);
        Mockito.when(mixed.inNamespace(namespace)).thenReturn(namespaced);
        Mockito.when(namespaced.withName(Mockito.anyString())).thenAnswer(i -> {
            Resource<Secret> resource = Mockito.mock(Resource.class);
            String name = i.getArgument(0);
            Mockito.when(resource.get()).thenAnswer(g -> secrets.get(name));
            return resource;
        });
        Mockito.when(client.resource(Mockito.any(Secret.class))).thenAnswer(i -> {
            Secret secret = i.getArgument(0);
            NamespaceableResource<Secret> resource = Mockito.mock(NamespaceableResource.class);
            Mockito.when(resource.create()).thenAnswer(c -> write(secret));
            Mockito.when(resource.update()).thenAnswer(c -> write(secret));
            Mockito.when(resource.delete()).thenAnswer(c -> {
                writes++;
                secrets.remove(secret.getMetadata().getName());
                return java.util.List.of();
            });
            return resource;
        });
    }

    private Secret write(Secret secret) {
        writes++;
        secrets.put(secret.getMetadata().getName(), secret);
        return secret;
    }

}
