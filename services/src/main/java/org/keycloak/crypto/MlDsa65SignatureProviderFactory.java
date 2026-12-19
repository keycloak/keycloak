package org.keycloak.crypto;

public class MlDsa65SignatureProviderFactory extends AbstractMlDsaSignatureProviderFactory {

    public static final String ID = Algorithm.ML_DSA_65;

    @Override
    public String getId() {
        return ID;
    }

    @Override
    protected String getAlgorithm() {
        return ID;
    }
}
