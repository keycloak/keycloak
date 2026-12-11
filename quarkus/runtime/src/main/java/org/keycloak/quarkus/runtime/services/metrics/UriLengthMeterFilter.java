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

package org.keycloak.quarkus.runtime.services.metrics;

import java.util.ArrayList;
import java.util.List;

import jakarta.inject.Singleton;

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.config.MeterFilter;

/**
 * Truncate excessively long URI tag values to prevent metrics backends from rejecting the entire batch
 * when a label value exceeds their limit (e.g. OTLP/Mimir caps at 2048 characters).
 */
@Singleton
public class UriLengthMeterFilter implements MeterFilter {

    static final int MAX_URI_TAG_LENGTH = 1024;
    static final String URI_TAG = "uri";

    @Override
    public Meter.Id map(Meter.Id id) {
        if (!HistogramMeterFilter.HTTP_SERVER_REQUESTS_METER_NAME.equals(id.getName())) {
            return id;
        }
        Tag uriTag = null;
        for (Tag tag : id.getTags()) {
            if (URI_TAG.equals(tag.getKey())) {
                uriTag = tag;
                break;
            }
        }
        if (uriTag == null || uriTag.getValue().length() <= MAX_URI_TAG_LENGTH) {
            return id;
        }
        List<Tag> updatedTags = new ArrayList<>(id.getTags().size());
        for (Tag tag : id.getTags()) {
            if (URI_TAG.equals(tag.getKey())) {
                updatedTags.add(Tag.of(URI_TAG, tag.getValue().substring(0, MAX_URI_TAG_LENGTH) + "..."));
            } else {
                updatedTags.add(tag);
            }
        }
        return id.replaceTags(updatedTags);
    }
}
