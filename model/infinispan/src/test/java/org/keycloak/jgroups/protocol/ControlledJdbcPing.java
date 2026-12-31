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

package org.keycloak.jgroups.protocol;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;

import org.jgroups.Address;
import org.jgroups.View;
import org.jgroups.protocols.PingData;
import org.jgroups.util.UUID;

/**
 * A controllable KEYCLOAK_JDBC_PING2 where we can overwrite the view, the data returned from the database, and simulate exceptions.
 */
public class ControlledJdbcPing extends KEYCLOAK_JDBC_PING2 {

    {
        allow_multiple_clusters = true;
    }

    private volatile List<PingData> pingData = List.of();
    private volatile Map<Address, Set<Address>> partitions = Map.of();
    private volatile Exception exception;
    private final Queue<HealthStatus> statusQueue = new ArrayDeque<>();

    public void enqueueStatus(HealthStatus... statuses) {
        statusQueue.addAll(Arrays.asList(statuses));
    }

    @Override
    public HealthStatus healthStatus() {
        return statusQueue.isEmpty() ? super.healthStatus() : statusQueue.poll();
    }

    @Override
    protected DiscoveryData readDiscoveryData(String cluster) throws Exception {
        if (exception != null) {
            throw exception;
        }
        return new DiscoveryData(pingData, partitions, pingData.stream().collect(java.util.stream.Collectors.toMap(PingData::getAddress, d -> Long.MAX_VALUE)));
    }

    public void setPingData(List<Address> coordinators) {
        setPingData(coordinators, Map.of());
    }

    public void setPingData(List<Address> coordinators, Map<Address, Integer> addressCount) {
        Map<Address, Set<Address>> partitions = new HashMap<>();
        this.pingData = coordinators.stream()
                .flatMap(address -> {
                    ArrayList<PingData> partition = new ArrayList<>();
                    PingData coord = new PingData(address, true).coord(true);
                    partition.add(coord);
                    ArrayList<Address> members = new ArrayList<>();
                    members.add(address);
                    if (addressCount.containsKey(address)) {
                        for (int i = 0; i < addressCount.get(address); i++) {
                            UUID a = new UUID(UUID.randomUUID());
                            partition.add(new PingData(a, true));
                            members.add(a);
                        }
                    }
                    coord.mbrs(members);
                    partitions.put(address, new HashSet<>(members));
                    return partition.stream();
                })
                .toList();
        this.partitions = partitions;
    }

    public void setException(Exception exception) {
        this.exception = exception;
    }

    public void setView(Address coordinator) {
        // view id is irrelevant
        this.view = View.create(coordinator, 1, coordinator);
    }
}
