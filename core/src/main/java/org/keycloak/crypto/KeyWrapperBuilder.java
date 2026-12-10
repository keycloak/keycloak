package org.keycloak.crypto;

import java.security.Key;
import java.security.cert.X509Certificate;
import java.util.List;
import javax.crypto.SecretKey;

public class KeyWrapperBuilder {

    private KeyWrapper keyWrapper;

    protected KeyWrapperBuilder() {
        keyWrapper = new KeyWrapper();
    }

    public KeyWrapperBuilder providerId(String providerId) {
        keyWrapper.setProviderId(providerId);
        return this;
    }

    public KeyWrapperBuilder providerPriority(long providerPriority) {
        keyWrapper.setProviderPriority(providerPriority);
        return this;
    }

    public KeyWrapperBuilder kid(String kid) {
        keyWrapper.setKid(kid);
        return this;
    }

    public KeyWrapperBuilder algorithm(String algorithm) {
        keyWrapper.setAlgorithm(algorithm);
        return this;
    }

    public KeyWrapperBuilder type(String type) {
        keyWrapper.setType(type);
        return this;
    }

    public KeyWrapperBuilder use(KeyUse use) {
        keyWrapper.setUse(use);
        return this;
    }

    public KeyWrapperBuilder status(KeyStatus status) {
        keyWrapper.setStatus(status);
        return this;
    }

    public KeyWrapperBuilder secretKey(SecretKey secretKey) {
        keyWrapper.setSecretKey(secretKey);
        return this;
    }

    public KeyWrapperBuilder publicKey(Key publicKey) {
        keyWrapper.setPublicKey(publicKey);
        return this;
    }

    public KeyWrapperBuilder privateKey(Key privateKey) {
        keyWrapper.setPrivateKey(privateKey);
        return this;
    }

    public KeyWrapperBuilder certificate(X509Certificate certificate) {
        keyWrapper.setCertificate(certificate);
        return this;
    }

    public KeyWrapperBuilder certificateChain(List<X509Certificate> certificateChain) {
        keyWrapper.setCertificateChain(certificateChain);
        return this;
    }

    public KeyWrapperBuilder defaultClientCertificate(boolean defaultClientCertificate) {
        keyWrapper.setIsDefaultClientCertificate(defaultClientCertificate);
        return this;
    }

    public KeyWrapperBuilder curve(String curve) {
        keyWrapper.setCurve(curve);
        return this;
    }

    public KeyWrapper build() {
        return keyWrapper;
    }
}
