package org.keycloak.crypto;

public class MlDsa87SignatureProviderFactory extends AbstractMlDsaSignatureProviderFactory {

    public static final String ID = Algorithm.ML_DSA_87;

    @Override
    public String getId() {
        return ID;
    }

    @Override
    protected String getAlgorithm() {
        return ID;
    }
}
