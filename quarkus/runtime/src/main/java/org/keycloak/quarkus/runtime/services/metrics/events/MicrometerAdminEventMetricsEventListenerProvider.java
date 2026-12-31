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

package org.keycloak.quarkus.runtime.services.metrics.events;

import java.util.List;
import java.util.Locale;

import org.keycloak.events.Event;
import org.keycloak.events.EventListenerProvider;
import org.keycloak.events.EventListenerTransaction;
import org.keycloak.events.admin.AdminEvent;
import org.keycloak.models.KeycloakSession;
import org.keycloak.utils.StringUtil;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Tag;
import org.jboss.logging.Logger;

/**
 * Counts admin events as a Micrometer counter. Only bounded values are used as tags (operation type, resource type,
 * error and realm), so no details like the resource path or the representation end up in the metrics.
 */
public class MicrometerAdminEventMetricsEventListenerProvider implements EventListenerProvider {

    private static final Logger logger = Logger.getLogger(MicrometerAdminEventMetricsEventListenerProvider.class);

    static final String REALM_TAG = "realm";
    static final String OPERATION_TAG = "operation";
    static final String RESOURCE_TAG = "resource";
    static final String ERROR_TAG = "error";
    private static final String NONE_TAG_VALUE = "none";

    private final EventListenerTransaction tx =
            new EventListenerTransaction((event, includeRepresentation) -> countEvent(event), null);
    private final Meter.MeterProvider<Counter> meterProvider;

    public MicrometerAdminEventMetricsEventListenerProvider(KeycloakSession session, Meter.MeterProvider<Counter> meterProvider) {
        this.meterProvider = meterProvider;
        session.getTransactionManager().enlistAfterCompletion(tx);
    }

    @Override
    public void onEvent(Event event) {
        // user events are handled by MicrometerUserEventMetricsEventListenerProvider
    }

    @Override
    public void onEvent(AdminEvent event, boolean includeRepresentation) {
        tx.addAdminEvent(event, includeRepresentation);
    }

    private void countEvent(AdminEvent event) {
        logger.debugf("Received admin event of type %s on %s in realm %s",
                event.getOperationType(), event.getResourceTypeAsString(), event.getRealmName());

        meterProvider.withTags(List.of(
                tag(OPERATION_TAG, event.getOperationType() != null ? format(event.getOperationType().name()) : null),
                tag(RESOURCE_TAG, format(event.getResourceTypeAsString())),
                tag(ERROR_TAG, event.getError()),
                tag(REALM_TAG, event.getRealmName())
        )).increment();
    }

    private static Tag tag(String tagName, String value) {
        // Prometheus Remote-Write does not allow empty label values, see MicrometerUserEventMetricsEventListenerProvider
        return Tag.of(tagName, StringUtil.isBlank(value) ? NONE_TAG_VALUE : value);
    }

    static String format(String value) {
        return value != null ? value.toLowerCase(Locale.ROOT) : null;
    }

    @Override
    public void close() {
        // unused
    }
}
