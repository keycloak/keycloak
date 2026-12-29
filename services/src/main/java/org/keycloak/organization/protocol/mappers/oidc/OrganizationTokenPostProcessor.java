package org.keycloak.organization.protocol.mappers.oidc;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jakarta.ws.rs.core.Response.Status;

import org.keycloak.OAuth2Constants;
import org.keycloak.OAuthErrorException;
import org.keycloak.models.ClientSessionContext;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.OrganizationModel;
import org.keycloak.models.ProtocolMapperModel;
import org.keycloak.models.UserModel;
import org.keycloak.organization.OrganizationProvider;
import org.keycloak.organization.utils.Organizations;
import org.keycloak.protocol.oidc.encode.AccessTokenContext;
import org.keycloak.protocol.oidc.encode.TokenContextEncoderProvider;
import org.keycloak.protocol.oidc.mappers.OIDCAttributeMapperHelper;
import org.keycloak.protocol.oidc.token.TokenInterceptorException;
import org.keycloak.protocol.oidc.token.TokenPostProcessor;
import org.keycloak.protocol.oidc.token.TokenPostProcessorContext;
import org.keycloak.representations.AccessToken;
import org.keycloak.representations.RefreshToken;
import org.keycloak.services.ErrorResponseException;
import org.keycloak.utils.JsonUtils;

public class OrganizationTokenPostProcessor implements TokenPostProcessor{

    private final KeycloakSession session;

    public OrganizationTokenPostProcessor(KeycloakSession session) {
        this.session = session;
    }

    @Override
    public void process(TokenPostProcessorContext context) {
        if (!Organizations.isEnabled(session)) {
            return;
        }

        RefreshToken refreshToken = context.refreshToken();

        if (isRefreshRequest(context)) {
            RefreshToken requestRefreshToken = context.requestRefreshToken();

            if (refreshToken != null) {
                if (isAllOrganizationsScope(session, requestRefreshToken.getScope())) {
                    refreshToken.getOtherClaims().remove(OAuth2Constants.ORGANIZATION);
                } else {
                    Object organizations = requestRefreshToken.getOtherClaims().get(OAuth2Constants.ORGANIZATION);

                    if (organizations != null) {
                        refreshToken.getOtherClaims().put(OAuth2Constants.ORGANIZATION, organizations);
                    }
                }
            }

            return;
        }

        OrganizationModel organization = session.getContext().getOrganization();
        ClientSessionContext clientSessionContext = context.clientSessionCtx();

        if (organization != null) {
            UserModel user = clientSessionContext.getClientSession().getUserSession().getUser();

            if (!isValidOrganizationMembership(organization, user)) {
                throw new TokenInterceptorException(OAuthErrorException.INVALID_REQUEST, OAuthErrorException.INVALID_TOKEN);
            }
        }

        if (!isInitialRefreshTokenIssuance(context)) {
            return;
        }

        String scopes = clientSessionContext.getScopeString(true);
        OrganizationScope scope = OrganizationScope.valueOfScope(session, scopes);
        OrganizationScope requestedScope = OrganizationScope.valueOfScope(session, clientSessionContext.getRequestedScopeString());

        if (scope == OrganizationScope.ALL || requestedScope == OrganizationScope.ALL) {
            return;
        }

        List<String> organizationIds;

        if (scope == OrganizationScope.SPECIFIC) {
            UserModel user = clientSessionContext.getClientSession().getUserSession().getUser();
            organizationIds = organization == null
                    ? scope.resolveOrganizations(user, scopes, session).map(OrganizationModel::getId).toList()
                    : List.of(organization.getId());
        } else if (organization != null) {
            organizationIds = List.of(organization.getId());
        } else {
            return;
        }

        refreshToken.getOtherClaims().put(OAuth2Constants.ORGANIZATION, organizationIds);
    }

    private static boolean isRefreshRequest(TokenPostProcessorContext context) {
        return context.requestRefreshToken() != null;
    }

    private static boolean isInitialRefreshTokenIssuance(TokenPostProcessorContext context) {
        return context.refreshToken() != null && !isRefreshRequest(context);
    }

    public static boolean isAllOrganizationsScope(KeycloakSession session, String scopes) {
        return OrganizationScope.valueOfScope(session, scopes) == OrganizationScope.ALL;
    }

    public static boolean restoreAccessTokenOrganizations(KeycloakSession session, AccessToken token,
                                                           UserModel user, ClientSessionContext clientSessionContext) {
        boolean lightweight = token.getId() != null && session.getProvider(TokenContextEncoderProvider.class)
                .getTokenContextFromTokenId(token.getId()).getTokenType() == AccessTokenContext.TokenType.LIGHTWEIGHT;
        ProtocolMapperModel mapper = clientSessionContext.getProtocolMappersStream()
                .filter(model -> OrganizationMembershipMapper.PROVIDER_ID.equals(model.getProtocolMapper()))
                .filter(model -> lightweight ? OIDCAttributeMapperHelper.includeInLightweightAccessToken(model)
                        : OIDCAttributeMapperHelper.includeInAccessToken(model))
                .filter(OIDCAttributeMapperHelper::isMultivalued)
                .filter(model -> Boolean.parseBoolean(model.getConfig().get(OrganizationMembershipMapper.ADD_ORGANIZATION_ID)))
                .findFirst().orElse(null);

        if (mapper == null) {
            return false;
        }

        String claimName = mapper.getConfig().get(OIDCAttributeMapperHelper.TOKEN_CLAIM_NAME);

        if (claimName == null) {
            claimName = OAuth2Constants.ORGANIZATION;
        }

        Object claim = token.getOtherClaims();

        for (String part : JsonUtils.splitClaimPath(claimName)) {
            claim = claim instanceof Map<?, ?> map ? map.get(part) : null;
        }

        if (claim != null && !(claim instanceof Map<?, ?>)) {
            throw new ErrorResponseException(OAuthErrorException.INVALID_GRANT, "Invalid organization grant", Status.BAD_REQUEST);
        }

        Set<String> granted = new HashSet<>();

        if (claim instanceof Map<?, ?> organizations) {
            for (Object value : organizations.values()) {
                if (!(value instanceof Map<?, ?> organization) || !(organization.get(OAuth2Constants.ORGANIZATION_ID) instanceof String id)) {
                    throw new ErrorResponseException(OAuthErrorException.INVALID_GRANT, "Invalid organization grant", Status.BAD_REQUEST);
                }

                granted.add(id);
            }
        }

        OrganizationScope.setGrantedOrganizationsFilter(session, organization -> granted.contains(organization.getId()));

        if (granted.size() == 1) {
            String id = granted.iterator().next();
            OrganizationModel organization = Organizations.getProvider(session).getById(id);
            validateOrganizationMembership(organization, user);
            session.getContext().setOrganization(organization);
        }

        return true;
    }

    public static void restoreGrantedOrganizations(KeycloakSession session, RefreshToken refreshToken, UserModel user, String requestedScopes) {
        if (isAllOrganizationsScope(session, refreshToken.getScope())) {
            if (requestedScopes != null && OrganizationScope.parseScopeValues(session, requestedScopes)
                    .filter(alias -> !alias.isEmpty() && !"*".equals(alias))
                    .map(Organizations.getProvider(session)::getByAlias)
                    .anyMatch(organization -> !isValidOrganizationMembership(organization, user))) {
                throw new ErrorResponseException(OAuthErrorException.INVALID_SCOPE, "Invalid organization requested", Status.BAD_REQUEST);
            }

            return;
        }

        Object claim = refreshToken.getOtherClaims().get(OAuth2Constants.ORGANIZATION);

        if (claim == null || !Organizations.isEnabled(session)) {
            return;
        }

        if (!(claim instanceof Collection<?> ids)) {
            throw new ErrorResponseException(OAuthErrorException.INVALID_GRANT, "Invalid organization grant", Status.BAD_REQUEST);
        }

        Set<String> granted = new HashSet<>();
        OrganizationProvider provider = Organizations.getProvider(session);
        OrganizationModel selectedOrganization = null;

        for (Object id : ids) {
            if (!(id instanceof String organizationId)) {
                throw new ErrorResponseException(OAuthErrorException.INVALID_GRANT, "Invalid organization grant", Status.BAD_REQUEST);
            }

            OrganizationModel organization = provider.getById(organizationId);
            validateOrganizationMembership(organization, user);

            granted.add(organization.getId());
            selectedOrganization = organization;
        }

        if (requestedScopes != null
                && OrganizationScope.parseScopeValues(session, requestedScopes)
                        .filter(alias -> !alias.isEmpty() && !"*".equals(alias))
                        .map(provider::getByAlias)
                        .anyMatch(organization -> organization == null || !granted.contains(organization.getId()))) {
            throw new ErrorResponseException(OAuthErrorException.INVALID_SCOPE, "Organization was not originally granted", Status.BAD_REQUEST);
        }

        OrganizationScope.setGrantedOrganizationsFilter(session, organization -> granted.contains(organization.getId()));

        if (granted.size() == 1) {
            session.getContext().setOrganization(selectedOrganization);
        }
    }

    public static void validateOrganizationMembership(OrganizationModel organization, UserModel user) {
        if (isValidOrganizationMembership(organization, user)) {
            return;
        }
        throw new ErrorResponseException(OAuthErrorException.INVALID_GRANT, "Invalid organization", Status.BAD_REQUEST);
    }

    private static boolean isValidOrganizationMembership(OrganizationModel organization, UserModel user) {
        return organization != null && organization.isEnabled() && user != null && organization.isMember(user);
    }
}
