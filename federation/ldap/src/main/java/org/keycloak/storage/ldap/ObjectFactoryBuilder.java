package org.keycloak.storage.ldap;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.HashSet;
import java.util.Hashtable;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import javax.naming.CommunicationException;
import javax.naming.Context;
import javax.naming.Name;
import javax.naming.NamingException;
import javax.naming.RefAddr;
import javax.naming.Reference;
import javax.naming.ldap.LdapContext;
import javax.naming.spi.NamingManager;
import javax.naming.spi.ObjectFactory;

import org.keycloak.models.LDAPConstants;
import org.keycloak.storage.ldap.idm.store.ldap.SessionBoundInitialLdapContext;
import org.keycloak.utils.KeycloakSessionUtil;

import org.jboss.logging.Logger;

/**
 * <p>A {@link javax.naming.spi.ObjectFactoryBuilder} implementation to filter out referral references if they do not
 * point to an LDAP URL.
 *
 * <p>When the LDAP provider encounters a referral, it tries to create an {@link ObjectFactory} from this builder.
 * If the referral reference contains an LDAP URL of a configured server, a {@link DirContextObjectFactory} is created
 * to handle the referral. Otherwise, a {@link CommunicationException} is thrown to indicate that the referral cannot be
 * processed.
 */
final class ObjectFactoryBuilder implements javax.naming.spi.ObjectFactoryBuilder, ObjectFactory {

    private static final Logger logger = Logger.getLogger(ObjectFactoryBuilder.class);
    private static final String IS_KC_OBJECT_FACTORY_BUILDER = "kc.jndi.object.factory.builder";

    static boolean isSet() {
        Hashtable<Object, Object> env = new Hashtable<>();

        env.put(ObjectFactoryBuilder.IS_KC_OBJECT_FACTORY_BUILDER, Boolean.TRUE);

        try {
            Object instance = NamingManager.getObjectInstance(null, null, null, env);

            if (instance != null && instance.getClass().getName().equals(ObjectFactoryBuilder.class.getName())) {
                return true;
            }
        } catch (Exception e) {
            throw new RuntimeException("Failed to determine if ObjectFactoryBuilder is set", e);
        }

        return false;
    }

    @Override
    public ObjectFactory createObjectFactory(Object obj, Hashtable<?, ?> environment) throws NamingException {
        if (logger.isTraceEnabled()) {
            logger.tracef("Creating ObjectFactory for object: %s", obj);
        }

        if (obj instanceof Reference ref) {
            String factoryClassName = ref.getFactoryClassName();

            if (factoryClassName != null) {
                logger.warnf("Referral refence contains an object factory %s but it will be ignored", factoryClassName);
            }

            String ldapUrl = getLdapUrl(ref);

            if (ldapUrl != null) {
                if (!isConfiguredServer(ldapUrl, environment)) {
                    throw new CommunicationException("Referral reference does not point to a configured LDAP server: " + ldapUrl);
                }

                return new DirContextObjectFactory(ldapUrl);
            }
        } else {
            logger.debugf("Unsupported reference object of type %s: ", obj);
            return this;
        }

        throw new CommunicationException("Referral reference does not contain an LDAP URL: " + obj);
    }

    @Override
    public Object getObjectInstance(Object obj, Name name, Context nameCtx, Hashtable<?, ?> env) {
        if (env != null && env.containsKey(IS_KC_OBJECT_FACTORY_BUILDER)) {
            return this;
        }
        return obj;
    }

    private String getLdapUrl(Reference ref) {
        for (int i = 0; i < ref.size(); i++) {
            RefAddr addr = ref.get(i);
            String addrType = addr.getType();

            if ("URL".equalsIgnoreCase(addrType)) {
                Object content = addr.getContent();

                if (content == null) {
                    return null;
                }

                String rawUrl = content.toString();

                for (String url : List.of(rawUrl.split(" "))) {
                    if (!url.toLowerCase().startsWith("ldap")) {
                        logger.warnf("Unsupported scheme from reference URL %s. Ignoring reference.", url);
                        return null;
                    }
                }

                return rawUrl;
            } else {
                logger.warnf("Ignoring address of type '%s' from referral reference", addrType);
            }
        }

        return null;
    }

    /**
     * <p>A referral is followed with the environment of the referring context, which carries the credentials the
     * connection binds with: the bind credentials of the federation service account, or the user's password on the
     * authentication path. Only a referral that stays on a server from the configured connection URL is followed, so
     * that those credentials are never sent to a host the administrator did not configure, and never over a transport
     * the administrator did not configure either.
     */
    private boolean isConfiguredServer(String rawUrl, Hashtable<?, ?> environment) {
        Object connectionUrl = environment == null ? null : environment.get(LDAPConstants.PROVIDER_CONNECTION_URL);

        if (connectionUrl == null) {
            logger.warn("No configured connection URL in the connection environment. Ignoring referral reference.");
            return false;
        }

        Set<String> servers = new HashSet<>();

        for (String url : connectionUrl.toString().trim().split("\\s+")) {
            String server = getServer(url);

            if (server != null) {
                servers.add(server);
            }
        }

        for (String url : List.of(rawUrl.split(" "))) {
            String server = getServer(url);

            if (server == null || !servers.contains(server)) {
                logger.warnf("Reference URL %s does not point to a configured LDAP server. Ignoring reference.", url);
                return false;
            }
        }

        return true;
    }

    /**
     * Returns the scheme, the host and the effective port of an LDAP URL, or {@code null} if the URL does not identify
     * a single endpoint. The scheme is part of the result so that a plain referral to a server configured as
     * {@code ldaps} is not followed, which would bind in cleartext. Userinfo is not part of an LDAP URL, so a URL
     * carrying it (for instance {@code ldap://configured@other}) does not identify a host either.
     */
    private static String getServer(String url) {
        int schemeEnd = url.indexOf("://");

        if (schemeEnd < 0) {
            return null;
        }

        String scheme = url.substring(0, schemeEnd).toLowerCase(Locale.ROOT);
        int defaultPort = switch (scheme) {
            case "ldap" -> 389;
            case "ldaps" -> 636;
            default -> -1;
        };

        if (defaultPort < 0) {
            return null;
        }

        String remaining = url.substring(schemeEnd + 3);
        int authorityEnd = remaining.length();

        for (char delimiter : new char[] {'/', '?', '#'}) {
            int index = remaining.indexOf(delimiter);

            if (index >= 0 && index < authorityEnd) {
                authorityEnd = index;
            }
        }

        try {
            URI uri = new URI(scheme + "://" + remaining.substring(0, authorityEnd));

            if (uri.getHost() == null || uri.getUserInfo() != null) {
                return null;
            }

            return scheme + "://" + uri.getHost().toLowerCase(Locale.ROOT) + ":" + (uri.getPort() == -1 ? defaultPort : uri.getPort());
        } catch (URISyntaxException e) {
            return null;
        }
    }

    private record DirContextObjectFactory(String ldapUrl) implements ObjectFactory {

        @Override
        public Object getObjectInstance(Object obj, Name name, Context nameCtx, Hashtable<?, ?> env) throws Exception {
            @SuppressWarnings("unchecked")
            Hashtable<Object, Object> newEnv = (Hashtable<Object, Object>) env.clone();
            // Only the provider URL is replaced, so the referral context keeps the configured connection URL and a
            // referral returned by the referred server is checked against the same set of servers.
            newEnv.put(LdapContext.PROVIDER_URL, ldapUrl);
            return new SessionBoundInitialLdapContext(KeycloakSessionUtil.getKeycloakSession(), newEnv, null);
        }
    }
}
