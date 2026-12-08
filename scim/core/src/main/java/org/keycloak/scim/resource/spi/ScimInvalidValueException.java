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

package org.keycloak.scim.resource.spi;

/**
 * Exception thrown when a value is not acceptable for an attribute, for example a password that does not meet the
 * password policy of the realm. It maps to the SCIM error type {@code invalidValue} (RFC 7644, Section 3.12).
 *
 * <p>The message may be a key of the message bundle, formatted with the given parameters.
 */
public class ScimInvalidValueException extends RuntimeException {

    private final Object[] parameters;

    public ScimInvalidValueException(String message, Object... parameters) {
        super(message);
        this.parameters = parameters;
    }

    public Object[] getParameters() {
        return parameters;
    }
}
