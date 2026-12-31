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
import java.util.concurrent.atomic.AtomicBoolean;

import org.keycloak.Config;
import org.keycloak.events.EventListenerProvider;
import org.keycloak.events.EventListenerProviderFactory;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.provider.EnvironmentDependentProviderFactory;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.provider.ProviderConfigurationBuilder;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.binder.BaseUnits;
import io.micrometer.core.instrument.config.MeterFilter;
import io.micrometer.core.instrument.config.MeterFilterReply;
import org.jboss.logging.Logger;

public class MicrometerAdminEventMetricsEventListenerProviderFactory implements EventListenerProviderFactory, EnvironmentDependentProviderFactory {

    private static final Logger logger = Logger.getLogger(MicrometerAdminEventMetricsEventListenerProviderFactory.class);

    private static final String ID = "micrometer-admin-event-metrics";
    private static final String MAX_ERROR_TAGS_OPTION = "maxErrorTags";
    private static final String MAX_RESOURCE_TAGS_OPTION = "maxResourceTags";
    private static final int DEFAULT_MAX_TAG_VALUES = 10000;
    private static final String DESCRIPTION_OF_EVENT_METER = "Keycloak admin events";
    // Micrometer naming convention that separates lowercase words with a . (dot) character.
    static final String ADMIN_EVENTS_METER_NAME = "keycloak.admin";

    private Meter.MeterProvider<Counter> meterProvider;

    @Override
    public EventListenerProvider create(KeycloakSession session) {
        return new MicrometerAdminEventMetricsEventListenerProvider(session, meterProvider);
    }

    @Override
    public void init(Config.Scope config) {
        addTagCardinalityFilter(MicrometerAdminEventMetricsEventListenerProvider.ERROR_TAG,
                config.getInt(MAX_ERROR_TAGS_OPTION, DEFAULT_MAX_TAG_VALUES));
        // custom resource types can be set by extensions, so limit them as well
        addTagCardinalityFilter(MicrometerAdminEventMetricsEventListenerProvider.RESOURCE_TAG,
                config.getInt(MAX_RESOURCE_TAGS_OPTION, DEFAULT_MAX_TAG_VALUES));

        meterProvider = Counter.builder(ADMIN_EVENTS_METER_NAME)
                .description(DESCRIPTION_OF_EVENT_METER)
                .baseUnit(BaseUnits.EVENTS).withRegistry(Metrics.globalRegistry);
    }

    @Override
    public void postInit(KeycloakSessionFactory factory) {
        // nothing to do
    }

    @Override
    public void close() {
        // nothing to do
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public boolean isGlobal() {
        return true;
    }

    private static void addTagCardinalityFilter(String tagKey, int maxTagValues) {
        AtomicBoolean logged = new AtomicBoolean(false);
        Metrics.globalRegistry.config().meterFilter(
                MeterFilter.maximumAllowableTags(ADMIN_EVENTS_METER_NAME, tagKey, maxTagValues, new MeterFilter() {
                    @Override
                    public MeterFilterReply accept(Meter.Id id) {
                        if (logged.compareAndSet(false, true)) {
                            logger.warnf("Meter '%s' exceeded the maximum number of %d tags for '%s', further new tag values will be denied. Tags: %s. Use the SPI options for %s to override that.", id.getName(), maxTagValues, tagKey, id.getTags(), ID);
                        }
                        return MeterFilterReply.DENY;
                    }
                }));
    }

    @Override
    public List<ProviderConfigProperty> getConfigMetadata() {
        return ProviderConfigurationBuilder.create()
                .property()
                .name(MAX_ERROR_TAGS_OPTION)
                .type(ProviderConfigProperty.INTEGER_TYPE)
                .defaultValue(DEFAULT_MAX_TAG_VALUES)
                .helpText("Maximum number of distinct error tag values before new values are denied to prevent metrics cardinality explosion.")
                .add()
                .property()
                .name(MAX_RESOURCE_TAGS_OPTION)
                .type(ProviderConfigProperty.INTEGER_TYPE)
                .defaultValue(DEFAULT_MAX_TAG_VALUES)
                .helpText("Maximum number of distinct resource type tag values before new values are denied to prevent metrics cardinality explosion.")
                .add()
                .build();
    }

    @Override
    public boolean isSupported(Config.Scope config) {
        Boolean enabled = config.getBoolean("enabled");
        return enabled != null && enabled;
    }

}
