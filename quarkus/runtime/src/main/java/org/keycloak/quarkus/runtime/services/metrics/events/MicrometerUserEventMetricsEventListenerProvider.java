/*
 * Copyright 2024 Red Hat, Inc. and/or its affiliates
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

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import org.keycloak.events.Details;
import org.keycloak.events.Errors;
import org.keycloak.events.Event;
import org.keycloak.events.EventListenerProvider;
import org.keycloak.events.EventListenerTransaction;
import org.keycloak.events.EventType;
import org.keycloak.events.admin.AdminEvent;
import org.keycloak.models.IdentityProviderModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.utils.StringUtil;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Tag;
import org.jboss.logging.Logger;

public class MicrometerUserEventMetricsEventListenerProvider implements EventListenerProvider {

    private static final Logger logger = Logger.getLogger(MicrometerUserEventMetricsEventListenerProvider.class);

    static final String REALM_TAG = "realm";
    static final String IDP_TAG = "idp";
    static final String CLIENT_ID_TAG = "client.id";
    static final String ERROR_TAG = "error";
    private static final String EVENT_TAG = "event";
    public static final String NONE_TAG_VALUE = "none";

    private final KeycloakSession session;
    private final boolean withIdp;
    private final boolean withRealm;
    private final boolean withClientId;
    private final boolean allowEmptyTags;
    private final HashSet<String> events;

    private final EventListenerTransaction tx =
            new EventListenerTransaction(null, this::countEvent);
    private final Meter.MeterProvider<Counter> meterProvider;

    public MicrometerUserEventMetricsEventListenerProvider(KeycloakSession session, boolean withIdp, boolean withRealm, boolean withClientId, boolean allowEmptyTags, HashSet<String> events, Meter.MeterProvider<Counter> meterProvider) {
        this.session = session;
        this.withIdp = withIdp;
        this.withRealm = withRealm;
        this.withClientId = withClientId;
        this.allowEmptyTags = allowEmptyTags;
        this.events = events;
        this.meterProvider = meterProvider;
        session.getTransactionManager().enlistAfterCompletion(tx);
    }

    @Override
    public void onEvent(Event event) {
        tx.addEvent(event);
    }

    private void countEvent(Event event) {
        logger.debugf("Received user event of type %s in realm %s",
                event.getType().name(), event.getRealmName());

        String eventTag = format(event.getType());
        if (events != null && !events.contains(eventTag)) {
            return;
        }

        List<Tag> tags = new ArrayList<>(5);

        tags.add(Tag.of(EVENT_TAG, eventTag));
        addTag(tags, ERROR_TAG, getError(event));

        if (withRealm) {
            addTag(tags, REALM_TAG, event.getRealmName());
        }

        if (withIdp) {
            addTag(tags, IDP_TAG, getIdentityProvider(event));
        }

        if (withClientId) {
            addTag(tags, CLIENT_ID_TAG, getClientId(event));
        }

        meterProvider.withTags(tags).increment();
    }

    @Override
    public void onEvent(AdminEvent event, boolean includeRepresentation) {
        // do nothing for now
    }

    private String getIdentityProvider(Event event) {
        if (event.getDetails() != null) {
            String identityProvider = event.getDetails().get(Details.IDENTITY_PROVIDER);
            if (identityProvider == null || getError(event) == null) {
                return identityProvider;
            }
            // When there is an error, the provider alias is user input and might not exist.
            // Validate it to avoid a metrics cardinality explosion.
            var realmSetInContext = session.getContext().getRealm();
            boolean resetContextNeeded = false;
            if (realmSetInContext == null || !Objects.equals(realmSetInContext.getId(), event.getRealmId())) {
                session.getContext().setRealm(session.realms().getRealm(event.getRealmId()));
                resetContextNeeded = true;
            }
            try {
                if (session.getContext().getRealm() != null) {
                    IdentityProviderModel byAlias = session.identityProviders().getByAlias(identityProvider);
                    if (byAlias != null) {
                        return identityProvider;
                    }
                }
            } finally {
                if (resetContextNeeded) {
                    session.getContext().setRealm(realmSetInContext);
                }
            }
        }
        return null;
    }


    private String getClientId(Event event) {
        // Don't use the clientId as a tag value of the event CLIENT_NOT_FOUND as it would lead to a metrics cardinality explosion
        return Errors.CLIENT_NOT_FOUND.equals(event.getError()) ? NONE_TAG_VALUE : event.getClientId();
    }

    private String getError(Event event) {
        String error = event.getError();
        if (error == null && event.getType().name().endsWith("_ERROR")) {
            error = NONE_TAG_VALUE;
        }
        return error;
    }

    private void addTag(List<Tag> tags, String tagName, String value) {
        if (StringUtil.isBlank(value)) {
            tags.add(Tag.of(tagName, allowEmptyTags ? "" : NONE_TAG_VALUE));
        } else {
            tags.add(Tag.of(tagName, value));
        }
    }

    public static String format(EventType type) {
        // Remove the error suffix so that all events have the same tag.
        // In dashboards, we can distinguish errors from non-errors by looking at the error tag.
        String name = type.name();
        if (name.endsWith("_ERROR")) {
            name = name.substring(0, name.length() - "_ERROR".length());
        }
        return name.toLowerCase(Locale.ROOT);
    }

    @Override
    public void close() {
        // unused
    }
}
