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

package org.keycloak.userprofile;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

import org.keycloak.models.AbstractKeycloakTransaction;
import org.keycloak.models.ClientModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.representations.userprofile.config.UPAttribute;
import org.keycloak.representations.userprofile.config.UPAttributePermissions;
import org.keycloak.representations.userprofile.config.UPConfig;
import org.keycloak.representations.userprofile.config.UPGroup;

import org.jboss.logging.Logger;

/**
 * Registers Declarative User Profile attributes for per-client "last login" tracking, so the
 * timestamps are displayed with proper labels in the admin console.
 * <p>
 * Attribute names and format (ISO-8601 {@link java.time.OffsetDateTime}, UTC) intentionally match
 * those previously written by the community keycloak-auditor SPI plugin
 * ({@code aud_usr_last-login_<clientId>} on the user, {@code aud_cls_last-login} on the client),
 * so deployments already using that plugin keep their existing per-client login history without
 * any conversion when they switch to this native implementation. The single global per-user
 * timestamp is tracked separately as {@link org.keycloak.models.UserModel#getLastSuccessfulAuthentication()},
 * a dedicated field rather than an attribute; see {@code LastSuccessfulAuthenticationMigrationResource}
 * for migrating a plugin-written {@code aud_usr_last-login} attribute into that field.
 */
public class LoginActivityAttributeRegistrar {

    private static final Logger logger = Logger.getLogger(LoginActivityAttributeRegistrar.class);

    public static final String GROUP_NAME = "audit";
    private static final String GROUP_HEADER = "Audit Information";
    private static final String ADMIN_ROLE = UserProfileConstants.ROLE_ADMIN;

    private static final String PER_CLIENT_ATTRIBUTE_PREFIX = "aud_usr_last-login";
    public static final String CLIENT_LAST_LOGIN_ATTRIBUTE = "aud_cls_last-login";

    /**
     * Matches {@code UPConfigUtils.ATTRIBUTE_NAME_PATTERN} ({@code [a-zA-Z0-9._-]+}). Client IDs that
     * are themselves valid user-profile attribute name characters (the common case) are embedded
     * as-is, preserving exact attribute-key compatibility with the community keycloak-auditor plugin.
     * Client IDs that aren't (e.g. SAML entity IDs/URLs containing ':' or '/') would otherwise produce
     * an invalid attribute name and make {@code UPConfigUtils.validate} reject the whole user profile
     * configuration, breaking logins for every client in the realm; those are sanitized and given a
     * collision-safe hash suffix instead.
     */
    private static final Pattern SAFE_ATTRIBUTE_NAME_CHARS = Pattern.compile("[a-zA-Z0-9._-]+");
    private static final Pattern UNSAFE_CHAR = Pattern.compile("[^a-zA-Z0-9._-]");

    /**
     * 16 bytes (128 bits) of the digest, not just enough to make an accidental collision between two
     * client IDs implausible (4 hex characters/16 bits previously let {@code client-42702} and
     * {@code client-77027} collide), but enough that deliberately finding another input hashing to a
     * specific target's value stays computationally infeasible even though {@code client.getId()} isn't
     * actually guaranteed to be outside attacker control - {@code ClientRepresentation.id} lets a caller
     * that can create clients choose it explicitly (see {@code RepresentationToModel.createClient}).
     */
    private static final int HASH_HEX_LENGTH = 32;

    /**
     * Every hashed-branch output (see {@link #perClientAttributeName}) ends in "_" followed by
     * {@link #HASH_HEX_LENGTH} lowercase hex characters. A literal client ID that happens to already end
     * that way would otherwise be able to take the no-suffix safe-passthrough branch and produce that
     * exact same string, impersonating whatever other client's hashed name it copies. Routing any such
     * literal through the hashed branch too (where it gets its own hash, from its own internal ID) means a
     * safe-passthrough output can never end in that shape, and a hashed-branch output always does - making
     * the two branches' outputs disjoint by construction, not just by relying on the hash being hard to forge.
     */
    private static final Pattern LOOKS_LIKE_HASH_SUFFIX = Pattern.compile(".*_[0-9a-f]{" + HASH_HEX_LENGTH + "}$");

    /** {@code USER_ATTRIBUTE.NAME} is a {@code VARCHAR(255)} column. */
    private static final int MAX_ATTRIBUTE_NAME_LENGTH = 255;

    /**
     * The global last-login attribute written by the community keycloak-auditor SPI plugin
     * ({@code aud_usr_last-login}, an ISO-8601 {@link java.time.OffsetDateTime} string). Core no
     * longer writes this attribute — the equivalent data lives in
     * {@link org.keycloak.models.UserModel#getLastSuccessfulAuthentication()} — but it is still
     * read by the one-off migration endpoint that backfills that field for existing plugin users.
     */
    public static final String LEGACY_GLOBAL_LAST_LOGIN_ATTRIBUTE = "aud_usr_last-login";

    private LoginActivityAttributeRegistrar() {
    }

    public static String perClientAttributeName(ClientModel client) {
        String clientId = client.getClientId();
        String prefix = PER_CLIENT_ATTRIBUTE_PREFIX + "_";

        if (SAFE_ATTRIBUTE_NAME_CHARS.matcher(clientId).matches() && !LOOKS_LIKE_HASH_SUFFIX.matcher(clientId).matches()) {
            String candidate = prefix + clientId;
            if (candidate.length() <= MAX_ATTRIBUTE_NAME_LENGTH) {
                return candidate;
            }
            // Falls through to the hashed/bounded form below; a client ID this long can't be embedded
            // as-is within the 255-character attribute name limit regardless of its characters.
        }

        // Hashing client.getId() (the realm-unique internal ID) rather than the human-chosen clientId string
        // means a different client can't forge this exact name by simply naming itself
        // "<sanitized prefix>_<hash>" - doing so would require producing the *other* client's internal ID's
        // hash, which - thanks to HASH_HEX_LENGTH - is infeasible even for a caller that can choose its own
        // internal ID (see HASH_HEX_LENGTH's Javadoc).
        String hash = sha256Hex(client.getId());
        String suffix = "_" + hash;
        String sanitized = UNSAFE_CHAR.matcher(clientId).replaceAll("_");
        int sanitizedBudget = MAX_ATTRIBUTE_NAME_LENGTH - prefix.length() - suffix.length();
        if (sanitized.length() > sanitizedBudget) {
            sanitized = sanitized.substring(0, Math.max(sanitizedBudget, 0));
        }
        return prefix + sanitized + suffix;
    }

    private static String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < HASH_HEX_LENGTH / 2; i++) {
                hex.append(String.format("%02x", digest[i]));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Ensures a per-client last-login attribute exists in the user profile configuration for the
     * given realm. Idempotent; only writes the configuration back if something actually changed.
     * <p>
     * The registration runs in its own transaction after the current one completed, so it never needs a second
     * database connection while the login holds one. If it fails, the next login for the client retries it.
     */
    public static void registerClientLoginAttribute(KeycloakSession session, RealmModel realm, ClientModel client) {
        String attrName = perClientAttributeName(client);
        String displayName = "Last Login (" + client.getClientId() + ")";
        String realmId = realm.getId();

        // Fast path: every login after a client's first already finds the attribute registered.
        if (isRegistered(session.getProvider(UserProfileProvider.class).getConfiguration(), attrName)) {
            return;
        }

        session.getTransactionManager().enlistAfterCompletion(new AbstractKeycloakTransaction() {
            @Override
            protected void commitImpl() {
                try {
                    // No context is passed: copying it would load the realm into the new transaction before the lock.
                    KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(),
                            innerSession -> register(innerSession, realmId, attrName, displayName));
                } catch (RuntimeException e) {
                    logger.warnf(e, "Failed to register last-login user profile attribute '%s' for realm '%s', retrying on the next login", attrName, realmId);
                }
            }

            @Override
            protected void rollbackImpl() {
            }
        });
    }

    private static void register(KeycloakSession session, String realmId, String attrName, String displayName) {
        // Locks before loading anything of the realm in this transaction, so the configuration read below is the
        // latest committed one. DeclarativeUserProfileProvider#setConfiguration takes the same lock for every other
        // writer (e.g. the admin user profile endpoint), so concurrent changes are merged instead of overwritten.
        session.realms().lockRealmForUpdate(realmId);
        RealmModel realm = session.realms().getRealm(realmId);
        if (realm == null) {
            return;
        }
        session.getContext().setRealm(realm);
        UserProfileProvider upp = session.getProvider(UserProfileProvider.class);

        UPConfig config = upp.getConfiguration();
        boolean modified = ensureGroup(config);
        modified |= ensureAttribute(config, attrName, displayName);

        if (modified) {
            logger.infof("Registered last-login user profile attribute '%s' for realm '%s'", attrName, realm.getName());
            upp.setConfiguration(config);
        }
    }

    private static boolean isRegistered(UPConfig config, String attrName) {
        return config.getAttributes() != null && config.getAttributes().stream().anyMatch(a -> attrName.equals(a.getName()));
    }

    private static boolean ensureGroup(UPConfig config) {
        if (config.getGroups() != null
                && config.getGroups().stream().anyMatch(g -> GROUP_NAME.equals(g.getName()))) {
            return false;
        }

        UPGroup group = new UPGroup();
        group.setName(GROUP_NAME);
        group.setDisplayHeader(GROUP_HEADER);
        config.addGroup(group);
        return true;
    }

    private static boolean ensureAttribute(UPConfig config, String name, String displayName) {
        if (config.getAttributes() != null) {
            boolean exists = config.getAttributes().stream().anyMatch(a -> name.equals(a.getName()));
            if (exists) {
                return false;
            }
        }

        UPAttribute attribute = new UPAttribute();
        attribute.setName(name);
        attribute.setDisplayName(displayName);
        attribute.setGroup(GROUP_NAME);
        attribute.setAnnotations(new HashMap<>());

        UPAttributePermissions permissions = new UPAttributePermissions();
        permissions.setView(new HashSet<>(Set.of(ADMIN_ROLE)));
        permissions.setEdit(new HashSet<>());
        attribute.setPermissions(permissions);

        if (config.getAttributes() == null) {
            config.setAttributes(new ArrayList<>());
        }
        config.getAttributes().add(attribute);
        return true;
    }
}
