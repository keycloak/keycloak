package org.keycloak.crypto;

public class MlDsa44SignatureProviderFactory extends AbstractMlDsaSignatureProviderFactory {

    public static final String ID = Algorithm.ML_DSA_44;

    @Override
    public String getId() {
        return ID;
    }

    @Override
    protected String getAlgorithm() {
        return ID;
    }
}
