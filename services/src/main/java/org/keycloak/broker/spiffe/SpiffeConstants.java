package org.keycloak.broker.spiffe;

/** Constants shared by SPIFFE client authentication and bundle parsing. */
public interface SpiffeConstants {

    /** OAuth {@code client_assertion_type} value for a SPIFFE JWT-SVID. */
    String CLIENT_ASSERTION_TYPE = "urn:ietf:params:oauth:client-assertion-type:jwt-spiffe";

    /** URI prefix for SPIFFE identifiers, including configured trust domains. */
    String SPIFFE_URI_PREFIX = "spiffe://";

    /** Bundle map member that maps trust domain names without a URI prefix to SPIFFE bundles. */
    String TRUST_DOMAINS = "trust_domains";

}
