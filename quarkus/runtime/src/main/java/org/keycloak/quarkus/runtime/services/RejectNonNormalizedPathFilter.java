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

package org.keycloak.quarkus.runtime.services;

import java.io.IOException;
import java.util.Objects;

import org.keycloak.config.HttpOptions;
import org.keycloak.quarkus.runtime.configuration.Configuration;
import org.keycloak.representations.idm.OAuth2ErrorRepresentation;
import org.keycloak.services.error.KeycloakErrorHandler;
import org.keycloak.services.error.ProblemDetail;
import org.keycloak.services.error.ProblemType;
import org.keycloak.util.JsonSerialization;

import io.quarkus.micrometer.runtime.binder.vertx.HttpRequestMetric;
import io.vertx.core.Handler;
import io.vertx.core.http.impl.HttpServerRequestInternal;
import io.vertx.ext.web.RoutingContext;
import org.jboss.logging.Logger;

/**
 * This filter rejects all paths that need normalization as of RFC3986 or that have double slashes.
 * This prevents path traversal that would circumvent path filtering applied by a proxy if that proxy would not apply
 * normalization of the path. In addition to that, the reverse proxy might not be aware of the additional path
 * of the double slashes that Keycloak performs.
 */
public class RejectNonNormalizedPathFilter implements Handler<RoutingContext> {
    private static final Logger LOGGER = Logger.getLogger(RejectNonNormalizedPathFilter.class);

    @Override
    public void handle(RoutingContext routingContext) {
        if (!Objects.equals(routingContext.request().path(), routingContext.normalizedPath())) {
            LOGGER.debugf("Request with a non-normalized path blocked: %s vs. %s", routingContext.request().path(), routingContext.normalizedPath());
            reject(routingContext, "missingNormalization", "Request path not normalized", "/rejected-non-normalized-path");
        } else if (routingContext.request().path().contains(";")) {
            // RFC 6570 defines matrix parameters that are separated with a semicolon in each path segment.
            // Keycloak does not use @MatrixParam, therefore any URL containing a semicolon is treated as invalid.
            // Once Keycloak starts using them in any of its APIs, consider enabling them only for specific paths,
            // as URL filtering would otherwise be quite hard for reverse proxies.
            LOGGER.debugf("Invalid character ';' found in the request path: %s", routingContext.request().path());
            reject(routingContext, "invalidCharacter", "Request path contains invalid character ';'", "/rejected-invalid-path-character");
        } else {
            routingContext.next();
        }
    }

    private static void reject(RoutingContext routingContext, String error, String description, String metricsTemplatePath) {
        String contentType = "application/json; charset=UTF-8";
        Object body = new OAuth2ErrorRepresentation(error, description);
        if (isAdminApiV2Path(routingContext.normalizedPath())) {
            // the Admin API v2 reports every error as an RFC 9457 problem
            contentType = ProblemDetail.MEDIA_TYPE;
            body = new ProblemDetail(ProblemType.VALIDATION_FAILED.getType(), ProblemType.VALIDATION_FAILED.getTitle(),
                    ProblemType.VALIDATION_FAILED.getStatus().getStatusCode(), description, null);
        }
        routingContext.response().headers().add("Content-Type", contentType);
        String jsonString;
        try {
            jsonString = JsonSerialization.writeValueAsString(body);
        } catch (IOException e) {
            jsonString = "";
        }
        setMetricsTemplatePath(routingContext, metricsTemplatePath);
        routingContext.response().setStatusCode(400).end(jsonString);
    }

    /**
     * The path must be normalized, otherwise a request such as {@code //admin/api/...} would not be recognized.
     * It still includes the configured relative path of the server.
     */
    private static boolean isAdminApiV2Path(String path) {
        String relativePath = Configuration.getConfigValue(HttpOptions.HTTP_RELATIVE_PATH).getValue();
        if (relativePath != null && !relativePath.equals("/")) {
            if (relativePath.endsWith("/")) {
                relativePath = relativePath.substring(0, relativePath.length() - 1);
            }
            if (!path.startsWith(relativePath + "/")) {
                return false;
            }
            path = path.substring(relativePath.length());
        }
        return KeycloakErrorHandler.isAdminApiV2Path(path);
    }

    // Without a template path, the raw request path becomes the metrics URI tag, causing unbounded cardinality.
    private static void setMetricsTemplatePath(RoutingContext routingContext, String templatePath) {
        Object metric = ((HttpServerRequestInternal) routingContext.request()).metric();
        if (metric instanceof HttpRequestMetric httpRequestMetric) {
            httpRequestMetric.setTemplatePath(templatePath);
        }
    }

}
