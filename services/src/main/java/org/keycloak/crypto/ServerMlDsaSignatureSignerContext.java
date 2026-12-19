package org.keycloak.crypto;

import org.keycloak.models.KeycloakSession;

public class ServerMlDsaSignatureSignerContext extends AsymmetricSignatureSignerContext {

    public ServerMlDsaSignatureSignerContext(KeycloakSession session, String algorithm) throws SignatureException {
        super(ServerAsymmetricSignatureSignerContext.getKey(session, algorithm));
    }

    public ServerMlDsaSignatureSignerContext(KeyWrapper key) {
        super(key);
    }
}
