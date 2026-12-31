package org.keycloak.tests.providers.client.policies;

import java.util.ArrayList;
import java.util.List;

import org.keycloak.Config;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.representations.idm.ClientPolicyExecutorConfigurationRepresentation;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.services.clientpolicy.ClientPolicyContext;
import org.keycloak.services.clientpolicy.context.AdminClientRegisterContext;
import org.keycloak.services.clientpolicy.context.AdminClientUpdateContext;
import org.keycloak.services.clientpolicy.executor.ClientPolicyExecutorProvider;
import org.keycloak.services.clientpolicy.executor.ClientPolicyExecutorProviderFactory;

/**
 * Test-only client policy executor that mutates {@link ClientRepresentation} fields on admin client
 * create/update events.
 */
public class CustomClientRepresentationMutatingExecutor implements
        ClientPolicyExecutorProviderFactory,
        ClientPolicyExecutorProvider<CustomClientRepresentationMutatingExecutor.Configuration> {

    public static final String PROVIDER_ID = "custom-client-rep-mutating-executor";
    public static final String MODE_SET_NAME = "set-name";
    public static final String MODE_SET_WEB_ORIGINS = "set-web-origins";
    public static final String MODE_SET_DEFAULT_SCOPES = "set-default-scopes";
    public static final String MODE_CLEAR_REDIRECT_URIS = "clear-redirect-uris";
    public static final String MODE_SET_PRIVATE_KEY_ATTRIBUTE = "set-private-key-attribute";
    public static final String PRIVATE_KEY_ATTRIBUTE = "saml.signing.private.key";
    public static final String POLICY_ATTRIBUTE = "policy-attribute";
    public static final String MODE_DISABLE_FORCE_POST_BINDING = "disable-force-post-binding";
    public static final String FORCE_POST_BINDING_ATTRIBUTE = "saml.force.post.binding";

    private Configuration configuration;

    @Override
    public ClientPolicyExecutorProvider<Configuration> create(KeycloakSession session) {
        return new CustomClientRepresentationMutatingExecutor();
    }

    @Override
    public String getId() {
        return PROVIDER_ID;
    }

    @Override
    public String getProviderId() {
        return PROVIDER_ID;
    }

    @Override
    public String getHelpText() {
        return "Test executor that mutates ClientRepresentation fields on admin create/update events.";
    }

    @Override
    public List<ProviderConfigProperty> getConfigProperties() {
        return List.of();
    }

    @Override
    public void init(Config.Scope config) {
    }

    @Override
    public void postInit(KeycloakSessionFactory factory) {
    }

    @Override
    public void close() {
    }

    @Override
    public Class<Configuration> getExecutorConfigurationClass() {
        return Configuration.class;
    }

    @Override
    public void setupConfiguration(Configuration config) {
        this.configuration = config;
    }

    @Override
    public void executeOnEvent(ClientPolicyContext context) {
        if (configuration == null) {
            return;
        }
        ClientRepresentation rep;
        if (context instanceof AdminClientRegisterContext registerContext) {
            rep = registerContext.getProposedClientRepresentation();
        } else if (context instanceof AdminClientUpdateContext updateContext) {
            rep = updateContext.getProposedClientRepresentation();
        } else {
            return;
        }
        if (rep == null) {
            return;
        }

        if (MODE_SET_NAME.equals(configuration.getMode())) {
            rep.setName("Policy Name");
        } else if (MODE_SET_WEB_ORIGINS.equals(configuration.getMode())) {
            rep.setWebOrigins(new ArrayList<>(List.of("https://origin.example.org", "")));
        } else if (MODE_SET_DEFAULT_SCOPES.equals(configuration.getMode())) {
            rep.setDefaultClientScopes(new ArrayList<>(List.of("email")));
        } else if (MODE_CLEAR_REDIRECT_URIS.equals(configuration.getMode())) {
            rep.setRedirectUris(new ArrayList<>());
        } else if (MODE_DISABLE_FORCE_POST_BINDING.equals(configuration.getMode())) {
            rep.getAttributes().put(FORCE_POST_BINDING_ATTRIBUTE, Boolean.FALSE.toString());
        } else if (MODE_SET_PRIVATE_KEY_ATTRIBUTE.equals(configuration.getMode())) {
            rep.getAttributes().put(PRIVATE_KEY_ATTRIBUTE, "private-key-material");
            rep.getAttributes().put(POLICY_ATTRIBUTE, "policy-value");
        }
    }

    public static class Configuration extends ClientPolicyExecutorConfigurationRepresentation {
        private String mode;

        public String getMode() {
            return mode;
        }

        public void setMode(String mode) {
            this.mode = mode;
        }
    }
}
