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

package org.keycloak.protocol.oidc.utils;

import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.keycloak.models.ClientModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.services.util.ResolveRelative;

import org.jboss.logging.Logger;

/**
 * Utility class for validating client host values against a client's registered URLs.
 * Used to prevent SSRF attacks by ensuring that dynamic host values (like client_session_host)
 * only reference hosts that are already configured and trusted for the client.
 * <p>
 * The trust model is: an administrator configures/opts in to create a client policy with the
 * {@code secure-client-node-hostname} executor. This gates the {@code register-node} write
 * endpoint against an admin-curated regex allowlist. Hostnames that pass that gate are stored
 * in {@code registeredNodes}. This utility therefore treats {@code registeredNodes} as a
 * pre-validated set and uses it (together with the management URL) as the source of allowed
 * hosts for dynamic values such as {@code client_session_host}.
 * <p>
 * Resolves [CVE-2026-4874] Server-Side Request Forgery via OIDC token endpoint.
 */
public class ClientHostUtils {

    private static final Logger logger = Logger.getLogger(ClientHostUtils.class);

    /**
     * Validates that a hostname matches one of the client's registered nodes
     * or the host component of the administrator-configured management URL.
     * <p>
     * Registered nodes are trusted here; if the {@code secure-client-node-hostname}
     * executor is active, hostnames will have been validated at registration time.
     * <p>
     * The value has to be a plain {@code host} or {@code host:port}. A value with a port is only
     * allowed if {@code host:port} is itself a registered node, or if it is the host and the port
     * (explicit, or the default of the scheme) of the management URL.
     *
     * @param hostname the hostname (or {@code host:port}) to validate
     * @param client   the client model containing registered nodes and management URL
     * @param session  the Keycloak session used for relative URL resolution
     * @return {@code true} if the hostname matches a registered node or the management URL host,
     *         {@code false} otherwise
     */
    public static boolean isHostAllowedForClient(String hostname, ClientModel client, KeycloakSession session) {
        if (hostname == null || hostname.trim().isEmpty()) {
            return false;
        }

        if (client == null) {
            return false;
        }

        // Bare host, or host:port when a port is present. The port is part of what gets matched.
        String hostAndPort = normalizeHostAndPort(hostname);

        // Start with hosts from registered cluster nodes and add the host from the management URL as a fallback.
        List<String> allowedHosts = extractHostsFromRegisteredNodes(client);
        addHostFromUrl(client.getManagementUrl(), client, session, allowedHosts);

        // Check if the hostname matches any allowed host (case-insensitive)
        for (String allowedHost : allowedHosts) {
            if (allowedHost != null && allowedHost.equalsIgnoreCase(hostAndPort)) {
                logger.debugf("Host '%s' matches allowed host '%s' for client '%s'",
                        hostname, allowedHost, client.getClientId());
                return true;
            }
        }
        logger.debugf("Host '%s' does not match any registered URL for client '%s'. Allowed hosts: %s",
                hostname, client.getClientId(), allowedHosts);
        return false;
    }

    /**
     * Returns the form of a {@code host} or {@code host:port} value that is compared with the allowed hosts:
     * the host without IPv6 brackets when there is no port, and {@code host:port} (IPv6 in brackets) when there is one.
     * Returns {@code null} for anything else, for example a value with user info, a path, a query or a fragment.
     */
    private static String normalizeHostAndPort(String hostPort) {
        if (hostPort == null) {
            return null;
        }

        try {
            // Bare IPv6 (e.g. "2001:db8::1") must be bracketed for the URI parser;
            // bracketed input (e.g. "[2001:db8::1]") is left as-is.
            String uriAuthority = looksLikeBareIpv6(hostPort) ? "[" + hostPort + "]" : hostPort;
            URI uri = new URI("https://" + uriAuthority);
            String host = uri.getHost();
            if (host == null) {
                logger.debugf("Could not parse hostname: %s", hostPort);
                return null;
            }
            int port = uri.getPort();
            String parsed = port == -1 ? host : host + ":" + port;
            // The value is later placed into a URL as it is, so it must not carry anything
            // other than the host and the port the parser found.
            if (!parsed.equals(uriAuthority)) {
                logger.debugf("Not a plain host or host:port: %s", hostPort);
                return null;
            }
            // URI.getHost() preserves brackets for IPv6 (e.g. "[2001:db8::1]");
            // strip them so the value round-trips to the bare form used as the node key.
            return port == -1 ? stripBrackets(host) : parsed;
        } catch (URISyntaxException e) {
            logger.debugf("Could not parse hostname: %s", hostPort);
            return null;
        }
    }

    private static boolean looksLikeBareIpv6(String host) {
        if (host.startsWith("[")) {
            return false;
        }
        int firstColon = host.indexOf(':');
        return firstColon >= 0 && host.indexOf(':', firstColon + 1) >= 0;
    }

    private static String stripBrackets(String s) {
        if (s == null) {
            return null;
        }
        return (s.startsWith("[") && s.endsWith("]")) ? s.substring(1, s.length() - 1) : s;
    }

    private static void addHostFromUrl(String url, ClientModel client, KeycloakSession session, List<String> hosts) {
        if (url == null || url.isEmpty()) {
            return;
        }

        try {
            URL resolved = new URL(ResolveRelative.resolveRelativeUri(session, client.getRootUrl(), url));
            String host = stripBrackets(resolved.getHost());
            if (host != null) {
                if (!hosts.contains(host)) {
                    hosts.add(host);
                }
                // Also allow the host together with the port the URL points to
                int port = resolved.getPort() != -1 ? resolved.getPort() : resolved.getDefaultPort();
                String hostAndPort = resolved.getHost() + ":" + port;
                if (port != -1 && !hosts.contains(hostAndPort)) {
                    hosts.add(hostAndPort);
                }
            }
        } catch (MalformedURLException e) {
            logger.debugf("Could not extract host from URL: %s", url);
        }
    }

    /**
     * Returns the hostnames of all registered cluster nodes for the client.
     * These are considered pre-validated because they were accepted through the
     * {@code secure-client-node-hostname} executor allowlist at registration time.
     */
    private static List<String> extractHostsFromRegisteredNodes(ClientModel client) {
        List<String> allowedHosts = new ArrayList<>();
        Optional.ofNullable(client.getRegisteredNodes())
                .ifPresent(nodes -> nodes.keySet().forEach(allowedHosts::add));
        return allowedHosts;
    }

    public static String formatAsUriHost(String host) {
        if (host == null) {
            return null;
        }
        // Check if it's an unbracketed IPv6 address (contains multiple colons)
        if (!host.startsWith("[") && host.contains(":") && host.indexOf(':') != host.lastIndexOf(':')) {
            return "[" + host + "]";
        }
        return host;
    }
}
