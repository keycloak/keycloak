package org.keycloak.rest.admin.api;

import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.Provider;

import org.keycloak.admin.api.AdminApi;
import org.keycloak.admin.api.AdminRootV2;
import org.keycloak.common.Profile;
import org.keycloak.models.KeycloakSession;
import org.keycloak.services.error.ProblemException;
import org.keycloak.services.error.ProblemType;
import org.keycloak.services.resources.admin.AdminCorsPreflightService;

@Provider
public class DefaultAdminRootV2 implements AdminRootV2 {

  @Context
  protected KeycloakSession session;

  @Override
  public AdminApi adminApi(String realmName) {
    checkApiEnabled();
    return new DefaultAdminApi(session, realmName);
  }

  @Override
  public Response preFlight() {
    checkApiEnabled();
    return new AdminCorsPreflightService().preflight();
  }

  private void checkApiEnabled() {
    if (!isAdminApiV2Enabled()) {
      throw new ProblemException(ProblemType.API_UNAVAILABLE, "The Admin API v2 is not enabled");
    }
  }

  public static boolean isAdminApiV2Enabled() {
    return Profile.isFeatureEnabled(Profile.Feature.CLIENT_ADMIN_API_V2); // There's currently only Client API for the new Admin API v2
  }
}
