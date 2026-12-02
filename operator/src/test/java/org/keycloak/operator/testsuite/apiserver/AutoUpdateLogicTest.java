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

package org.keycloak.operator.testsuite.apiserver;

import java.util.Map;

import org.keycloak.operator.update.impl.AutoUpdateLogic;

import io.fabric8.kubeapitest.junit.EnableKubeAPIServer;
import io.fabric8.kubernetes.api.model.ObjectMeta;
import io.fabric8.kubernetes.api.model.OwnerReferenceBuilder;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.batch.v1.Job;
import io.fabric8.kubernetes.api.model.batch.v1.JobBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnableKubeAPIServer
public class AutoUpdateLogicTest {

    static KubernetesClient client;

    @Test
    public void testFindPodForJobChecksOwner() {
        Job job = client.resource(new JobBuilder()
                .withNewMetadata().withName("update-job").endMetadata()
                .withNewSpec()
                .withNewTemplate()
                .withNewSpec()
                .addNewContainer().withName("kc").withImage("example").endContainer()
                .withRestartPolicy("Never")
                .endSpec()
                .endTemplate()
                .endSpec()
                .build()).create();

        // the api server generates a selector that includes the controller-uid label
        var selector = job.getSpec().getSelector();
        assertTrue(selector.getMatchLabels().containsKey("batch.kubernetes.io/controller-uid"));

        // matches the selector, but isn't owned by the job
        client.resource(pod("not-owned", selector.getMatchLabels(), null)).create();
        assertTrue(AutoUpdateLogic.findPodForJob(client, job).isEmpty());

        // owned by another controller
        client.resource(pod("other-owner", selector.getMatchLabels(), "some-other-uid")).create();
        assertTrue(AutoUpdateLogic.findPodForJob(client, job).isEmpty());

        // owned by the job
        client.resource(pod("owned", selector.getMatchLabels(), job.getMetadata().getUid())).create();
        var found = AutoUpdateLogic.findPodForJob(client, job);
        assertEquals("owned", found.map(Pod::getMetadata).map(ObjectMeta::getName).orElseThrow());
    }

    private static Pod pod(String name, Map<String, String> labels, String ownerUid) {
        var builder = new PodBuilder()
                .withNewMetadata().withName(name).withLabels(labels).endMetadata()
                .withNewSpec().addNewContainer().withName("kc").withImage("example").endContainer().endSpec();
        if (ownerUid != null) {
            builder.editMetadata().withOwnerReferences(new OwnerReferenceBuilder()
                    .withApiVersion("batch/v1")
                    .withKind("Job")
                    .withName("update-job")
                    .withUid(ownerUid)
                    .withController(true)
                    .build()).endMetadata();
        }
        return builder.build();
    }

}
