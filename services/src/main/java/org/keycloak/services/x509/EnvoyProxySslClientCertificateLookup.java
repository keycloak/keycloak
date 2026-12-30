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
package org.keycloak.services.x509;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;

import org.keycloak.common.util.PemUtils;
import org.keycloak.http.HttpRequest;

import org.jboss.logging.Logger;

public class EnvoyProxySslClientCertificateLookup implements X509ClientCertificateLookup {

    private static final Logger logger = Logger.getLogger(EnvoyProxySslClientCertificateLookup.class);

    protected final static String XFCC_HEADER = "x-forwarded-client-cert";
    protected final static String XFCC_HEADER_CERT_KEY = "Cert";
    protected final static String XFCC_HEADER_CHAIN_KEY = "Chain";

    @Override
    public void close() {
    }


    /**
     * Extracts the client certificate chain from the HTTP request forwarded by Envoy.
     *
     * Envoy encodes the client certificate and the certificate chain in the  header in following format:
     *
     *   x-forwarded-client-cert: key1="url encoded value 1";key2="url encoded value 2";...
     *
     * A proxy appends its own element after a comma, so the header can hold several elements. Only
     * the last one was added by the proxy Keycloak is deployed behind.
     *
     * Following keys are supported by this implementation:
     *
     * 1. Cert - The entire client certificate in URL encoded PEM format.
     * 2. Chain - The entire client certificate chain (including the leaf certificate) in URL encoded PEM format.
     *
     * For Envoy documentation, see
     * https://www.envoyproxy.io/docs/envoy/latest/configuration/http/http_conn_man/headers#x-forwarded-client-cert
     *
     * @param httpRequest The HTTP request forwarded by Envoy.
     * @return The client certificate chain extracted from the HTTP request.
     */
    @Override
    public X509Certificate[] getCertificateChain(HttpRequest httpRequest) throws GeneralSecurityException {
        if (!httpRequest.isProxyTrusted()) {
            logger.warnv("HTTP header \"{0}\" is not trusted", XFCC_HEADER);
            return null;
        }

        List<String> xfccValues = httpRequest.getHttpHeaders().getRequestHeader(XFCC_HEADER);
        if (xfccValues == null || xfccValues.isEmpty()) {
            return null;
        }

        X509Certificate[] certs = null;

        try {
            for (String token : split(lastElement(xfccValues.get(xfccValues.size() - 1)), ';')) {
                int index = token.indexOf("=");
                if (index != -1) {
                    String key = token.substring(0, index).trim();
                    String value = token.substring(index + 1).trim();

                    if (key.equals(XFCC_HEADER_CHAIN_KEY)) {
                        // Chain contains the entire chain including the leaf certificate so we can stop processing the element.
                        certs = PemUtils.decodeCertificates(decodeValue(value));
                        break;
                    } else if (key.equals(XFCC_HEADER_CERT_KEY)) {
                        // Cert contains only the leaf certificate. We need to continue processing the element in case Chain is present.
                        certs = PemUtils.decodeCertificates(decodeValue(value));
                    }
                }
            }
        } catch (Exception e) {
            logger.warnv("Failed to extract client certificate from x-forwarded-client-cert header: {0}",
                    e.getMessage());
            throw new SecurityException("Failed to extract client certificate from x-forwarded-client-cert header", e);
        }

        return certs;
    }

    /**
     * Returns the element a proxy appended last, which is the one describing the TLS connection the
     * header is reporting on. Earlier elements were added further upstream, and include whatever the
     * client itself sent when the proxy appends to the header rather than resetting it.
     */
    private static String lastElement(String headerValue) {
        List<String> elements = split(headerValue, ',');
        return elements.isEmpty() ? "" : elements.get(elements.size() - 1);
    }

    /**
     * Splits on separators that are not inside a quoted value. Envoy quotes a value holding a comma
     * or a semicolon, such as a subject distinguished name, so splitting on every occurrence lets a
     * value supply the key that follows it. A quote left open gives no element or key boundary at
     * all, so such a header is rejected rather than parsed.
     */
    private static List<String> split(String value, char separator) {
        List<String> parts = new ArrayList<>();
        boolean quoted = false;
        int start = 0;

        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '"') {
                quoted = !quoted;
            } else if (c == separator && !quoted) {
                addPart(parts, value.substring(start, i));
                start = i + 1;
            }
        }

        if (quoted) {
            throw new IllegalArgumentException("Unbalanced quote in " + XFCC_HEADER + " header");
        }

        addPart(parts, value.substring(start));

        return parts;
    }

    private static void addPart(List<String> parts, String part) {
        part = part.trim();
        if (!part.isEmpty()) {
            parts.add(part);
        }
    }

    private String decodeValue(String value) {
        // Remove enclosing quotes if present.
        if (value.startsWith("\"") && value.endsWith("\"")) {
            value = value.substring(1, value.length() - 1);
        }
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

}
