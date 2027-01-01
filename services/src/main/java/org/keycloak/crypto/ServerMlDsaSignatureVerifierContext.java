package org.keycloak.crypto;

import org.keycloak.common.VerificationException;
import org.keycloak.models.KeycloakSession;

public class ServerMlDsaSignatureVerifierContext extends AsymmetricSignatureVerifierContext {

    public ServerMlDsaSignatureVerifierContext(KeycloakSession session, String kid, String algorithm) throws VerificationException {
        super(ServerAsymmetricSignatureVerifierContext.getKey(session, kid, algorithm));
    }

    public ServerMlDsaSignatureVerifierContext(KeyWrapper key) {
        super(key);
    }
}
