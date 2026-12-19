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

package org.keycloak.models.jpa;

import java.util.Objects;

import org.keycloak.Config;
import org.keycloak.common.util.StackUtil;

import org.jboss.logging.Logger;

/**
 * Verifies that an entity found by a name-like identifier (realm name, client ID, role name, alias, ...) matches the
 * requested value exactly. Databases with case-insensitive collations (for example MySQL, MariaDB or Microsoft SQL
 * Server) return entities whose identifier differs from the requested one only in its case.
 * <p>
 * When strict matching is disabled, mismatches are accepted and a warning is logged so that references can be
 * cleaned up before strict matching is enforced.
 */
public final class StrictNameMatching {

    private static final Logger logger = Logger.getLogger(StrictNameMatching.class);

    public static final String CONFIG_KEY = "strictNameMatching";

    private StrictNameMatching() {
    }

    /**
     * Reads the option from the provider configuration and logs a warning at startup if strict matching is disabled.
     *
     * @param spiName name of the SPI whose provider is configured, for example "realm"
     */
    public static boolean isStrict(Config.Scope config, String spiName) {
        boolean strict = config.getBoolean(CONFIG_KEY, true);
        if (!strict) {
            logger.warnf("Strict, case-sensitive name matching is disabled for the %s provider. Lookups that only match through a case-insensitive database collation are accepted and logged as a warning. Fix the references and remove the option '--spi-%s--jpa--strict-name-matching', as it will be removed in a future release.", spiName, spiName);
        }
        return strict;
    }

    /**
     * @param strict if {@code false}, accept mismatches and log a warning
     * @param type descriptive name of the identifier for the log message, for example "realm"
     * @param requested the value used for the lookup
     * @param actual the value stored in the matched entity
     * @return {@code true} if the entity can be used, {@code false} if it must be treated as not found
     */
    public static boolean matches(boolean strict, String type, String requested, String actual) {
        if (Objects.equals(requested, actual)) {
            return true;
        }
        if (strict) {
            logger.debugf("Ignoring %s '%s' as it only matches '%s' by case-insensitive database collation", type, requested, actual);
            return false;
        }
        logger.warnf("The %s '%s' was found using the name '%s' that differs in case. This lookup will fail once strict name matching is enforced, update the reference to use the exact name. To see the caller, add the MDC keys of the request to the log format (for example realmName, clientId or ipAddress) or set the logger org.keycloak.STACK_TRACE to trace.%s", type, actual, requested, StackUtil.getShortStackTrace());
        return true;
    }
}
