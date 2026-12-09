/*
 * Copyright 2016 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.keys.infinispan;

import org.keycloak.crypto.PublicKeysWrapper;

/**
 * @author <a href="mailto:mposolda@redhat.com">Marek Posolda</a>
 */
public class PublicKeysEntry {

    private final int lastRequestTime;

    private final PublicKeysWrapper currentKeys;

    /** The loader's source discriminator at the time these keys were fetched. */
    private final String keySource;

    public PublicKeysEntry(int lastRequestTime, PublicKeysWrapper currentKeys, String keySource) {
        this.lastRequestTime = lastRequestTime;
        this.currentKeys = currentKeys;
        this.keySource = keySource;
    }

    public int getLastRequestTime() {
        return lastRequestTime;
    }

    public PublicKeysWrapper getCurrentKeys() {
        return currentKeys;
    }

    /**
     * @return the discriminator to compare with the current loader's source, or {@code null} for model-key-only loaders
     */
    public String getKeySource() {
        return keySource;
    }
}
