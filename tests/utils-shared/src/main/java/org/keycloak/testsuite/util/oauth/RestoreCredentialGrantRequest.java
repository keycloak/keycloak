package org.keycloak.testsuite.util.oauth;

import java.io.IOException;

import org.keycloak.OAuth2Constants;
import org.keycloak.util.TokenUtil;

import org.apache.http.client.methods.CloseableHttpResponse;

public class RestoreCredentialGrantRequest extends AbstractHttpPostRequest<RestoreCredentialGrantRequest, AccessTokenResponse> {

    private final String restoreCredential;

    RestoreCredentialGrantRequest(String restoreCredential, AbstractOAuthClient<?> client) {
        super(client);
        this.restoreCredential = restoreCredential;
    }

    @Override
    protected String getEndpoint() {
        return client.getEndpoints().getToken();
    }

    public RestoreCredentialGrantRequest dpopProof(String dpopProof) {
        header(TokenUtil.TOKEN_TYPE_DPOP, dpopProof);
        return this;
    }

    protected void initRequest() {
        parameter(OAuth2Constants.GRANT_TYPE, OAuth2Constants.RESTORE_CREDENTIAL_GRANT_TYPE);
        parameter(OAuth2Constants.RESTORE_CREDENTIAL, restoreCredential);
        scope();
    }

    @Override
    protected AccessTokenResponse toResponse(CloseableHttpResponse response) throws IOException {
        return new AccessTokenResponse(response);
    }

}
