/*
 * Copyright 2016 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.keys;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.GeneralSecurityException;
import java.security.cert.CertPath;
import java.security.cert.CertPathValidator;
import java.security.cert.CertificateFactory;
import java.security.cert.PKIXParameters;
import java.security.cert.TrustAnchor;
import java.security.cert.X509Certificate;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Set;

import org.keycloak.Config;
import org.keycloak.common.crypto.CryptoIntegration;
import org.keycloak.common.util.KeystoreUtil;
import org.keycloak.component.ComponentModel;
import org.keycloak.component.ComponentValidationException;
import org.keycloak.crypto.Algorithm;
import org.keycloak.crypto.KeyWrapper;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.provider.ConfigurationValidationHelper;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.provider.ProviderConfigurationBuilder;
import org.keycloak.utils.FeatureHelper;

import org.jboss.logging.Logger;

import static org.keycloak.keys.Attributes.KID_KEY;
import static org.keycloak.provider.ProviderConfigProperty.LIST_TYPE;
import static org.keycloak.provider.ProviderConfigProperty.STRING_TYPE;

/**
 * @author <a href="mailto:sthorger@redhat.com">Stian Thorgersen</a>
 */
public class JavaKeystoreKeyProviderFactory implements KeyProviderFactory {
    private static final Logger logger = Logger.getLogger(JavaKeystoreKeyProviderFactory.class);

    public static final String ID = "java-keystore";

    public static final String KEYSTORES_PATH_INIT_KEY = "keystores-path";

    public static final String KEYSTORE_KEY = "keystore";
    public static final ProviderConfigProperty KEYSTORE_PROPERTY = new ProviderConfigProperty(KEYSTORE_KEY, "Keystore",
            """
            Path to the keystore file. The keystore should be located inside a folder named like the realm name inside
            the main keystores directory (by default `data` directory under {project_name}'s installation folder). For a
            realm called `test` the keystore file should located inside `${kc.home.dir}/data/test`. This way the keystore
            file is isolated between different realms. If the path is relative, the file will be located from that folder.
            """,
            STRING_TYPE, null);

    public static final String KEYSTORE_PASSWORD_KEY = "keystorePassword";
    public static final ProviderConfigProperty KEYSTORE_PASSWORD_PROPERTY = new ProviderConfigProperty(KEYSTORE_PASSWORD_KEY, "Keystore Password", "Password for the keys", STRING_TYPE, null, true);

    public static final String KEYSTORE_TYPE_KEY = "keystoreType";

    // Initialization of this property is postponed to "init()" due the CryptoProvider must be set
    private ProviderConfigProperty keystoreTypeProperty;

    public static final String KEY_ALIAS_KEY = "keyAlias";
    public static final ProviderConfigProperty KEY_ALIAS_PROPERTY = new ProviderConfigProperty(KEY_ALIAS_KEY, "Key Alias", "Alias for the private key", STRING_TYPE, null);

    public static final String KEY_PASSWORD_KEY = "keyPassword";
    public static final ProviderConfigProperty KEY_PASSWORD_PROPERTY = new ProviderConfigProperty(KEY_PASSWORD_KEY, "Key Password", "Password for the private key", STRING_TYPE, null, true);

    private static final String HELP_TEXT = "Loads keys from a Java keys file";

    private List<ProviderConfigProperty> configProperties;
    private Path keystoresPath;

    @Override
    public void init(Config.Scope config) {
        this.keystoresPath = Paths.get(config.get(KEYSTORES_PATH_INIT_KEY, System.getProperty("kc.home.dir") + "/data")).normalize();
        String[] supportedKeystoreTypes = CryptoIntegration.getProvider().getSupportedKeyStoreTypes()
                .map(KeystoreUtil.KeystoreFormat::toString)
                .toArray(String[]::new);
        this.keystoreTypeProperty = new ProviderConfigProperty(KEYSTORE_TYPE_KEY, "Keystore Type",
                "Keystore type. This parameter is not mandatory. If omitted, the type will be detected from keystore file or default keystore type will be used", LIST_TYPE,
                supportedKeystoreTypes.length > 0 ? supportedKeystoreTypes[0] : null, supportedKeystoreTypes);

        configProperties = ProviderConfigurationBuilder.create()
                .property(Attributes.PRIORITY_PROPERTY)
                .property(Attributes.ENABLED_PROPERTY)
                .property(Attributes.ACTIVE_PROPERTY)
                .property(mergedAlgorithmProperties())
                .property(KEYSTORE_PROPERTY)
                .property(KEYSTORE_PASSWORD_PROPERTY)
                .property(keystoreTypeProperty)
                .property(KEY_ALIAS_PROPERTY)
                .property(KEY_PASSWORD_PROPERTY)
                .property(Attributes.KEY_USE_PROPERTY)
                .build();
    }

    @Override
    public KeyProvider create(KeycloakSession session, ComponentModel model) {
        return new JavaKeystoreKeyProvider(keystoresPath, session.getContext().getRealm(), model, session.vault());
    }

    @Override
    public void validateConfiguration(KeycloakSession session, RealmModel realm, ComponentModel model) throws ComponentValidationException {
        String kid = model.get(KID_KEY);

        if (kid == null) {
            kid = KeycloakModelUtils.generateId();
            model.put(KID_KEY, kid);
        }

        ConfigurationValidationHelper.check(model)
                .checkLong(Attributes.PRIORITY_PROPERTY, false)
                .checkBoolean(Attributes.ENABLED_PROPERTY, false)
                .checkBoolean(Attributes.ACTIVE_PROPERTY, false)
                .checkSingle(KEYSTORE_PROPERTY, true)
                .checkSingle(KEYSTORE_PASSWORD_PROPERTY, true)
                .checkSingle(keystoreTypeProperty, false)
                .checkSingle(KEY_ALIAS_PROPERTY, true)
                .checkSingle(KEY_PASSWORD_PROPERTY, true);

        Path realmDir = keystoresPath.resolve(realm.getName()).normalize();
        Path keystorePath = Paths.get(model.get(KEYSTORE_KEY)).normalize();
        if (!keystorePath.isAbsolute()) {
            keystorePath = realmDir.resolve(keystorePath).normalize();
        }
        if (!keystorePath.startsWith(realmDir)) {
            throw new ComponentValidationException(String.format(
                    "Keystore file '%s' is not under the realm directory '%s'", keystorePath, keystoresPath.resolve(realm.getName())));
        }

        try {
            KeyWrapper key = new JavaKeystoreKeyProvider(keystoresPath, realm, model, session.vault()).loadKey(keystoresPath, realm, model);
            validateCertificateChain(key.getCertificateChain());
        } catch(GeneralSecurityException e) {
            logger.error("Failed to load keys.", e);
            throw new ComponentValidationException("Certificate error on server. " + e.getMessage(), e);
        } catch (Throwable t) {
            logger.error("Failed to load keys.", t);
            throw new ComponentValidationException("Failed to load keys. " + t.getMessage(), t);
        }
    }

    /**
     * <p>Validates the certificate chain in the store entry if it exists.</p>
     *
     * @param certificates
     * @throws GeneralSecurityException
     */
    private static void validateCertificateChain(List<X509Certificate> certificates) throws GeneralSecurityException {
        if (certificates == null || certificates.isEmpty()) {
            return;
        }

        // The topmost certificate is the trust anchor; it must itself be valid (e.g. not expired).
        X509Certificate top = certificates.get(certificates.size() - 1);
        top.checkValidity();

        // A single certificate is not a chain; there is nothing further to validate.
        if (certificates.size() == 1) {
            return;
        }

        Set<TrustAnchor> anchors = new HashSet<>();
        anchors.add(new TrustAnchor(top, null));

        PKIXParameters params = new PKIXParameters(anchors);

        params.setRevocationEnabled(false);

        // Validate the path from the leaf up to (but excluding) the trust anchor.
        List<X509Certificate> path = certificates.subList(0, certificates.size() - 1);
        CertPath certPath = CertificateFactory.getInstance("X.509").generateCertPath(path);
        CertPathValidator validator = CertPathValidator.getInstance(CertPathValidator.getDefaultType());

        validator.validate(certPath, params);
    }

    // merge the algorithms supported for RSA and EC keys and provide them as one configuration property
    private static ProviderConfigProperty mergedAlgorithmProperties() {
        List<String> algorithms = new LinkedList<>();
        algorithms.add(Algorithm.AES);
        algorithms.add(Algorithm.EdDSA);
        algorithms.add(Algorithm.ES256);
        algorithms.add(Algorithm.ES384);
        algorithms.add(Algorithm.ES512);
        algorithms.addAll(Attributes.HS_ALGORITHM_PROPERTY.getOptions());
        algorithms.addAll(Attributes.RS_ALGORITHM_PROPERTY.getOptions());
        algorithms.addAll(Attributes.RS_ENC_ALGORITHM_PROPERTY.getOptions());
        algorithms.addAll(GeneratedEcdhKeyProviderFactory.ECDH_ALGORITHM_PROPERTY.getOptions());
        if (FeatureHelper.isMlDsaOAuthEnabled()) {
            algorithms.addAll(GeneratedMlDsaKeyProviderFactory.SUPPORTED_ALGORITHMS);
        }

        return new ProviderConfigProperty(Attributes.RS_ALGORITHM_PROPERTY.getName(), Attributes.RS_ALGORITHM_PROPERTY.getLabel(),
                Attributes.RS_ALGORITHM_PROPERTY.getHelpText(), Attributes.RS_ALGORITHM_PROPERTY.getType(),
                Attributes.RS_ALGORITHM_PROPERTY.getDefaultValue(), algorithms.toArray(String[]::new));

    }

    @Override
    public String getHelpText() {
        return HELP_TEXT;
    }

    @Override
    public List<ProviderConfigProperty> getConfigProperties() {
        return this.configProperties;
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public List<ProviderConfigProperty> getConfigMetadata() {
        return ProviderConfigurationBuilder.create()
                .property()
                .name(KEYSTORES_PATH_INIT_KEY)
                .type("string")
                .helpText(
                        """
                        The parent directory where the keystore files should be placed. The default value is the keycloak
                        data folder "${kc.home.dir}/data". In order to isolate keystores between realms, the final keystore
                        files should be placed in a folder with the realm name inside this directory. For example:
                        "${kc.home.dir}/data/{realm-name}/keystore.jks".
                        """
                )
                .add()
                .build();
    }
}
