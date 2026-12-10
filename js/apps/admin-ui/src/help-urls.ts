const adminGuide = "https://www.keycloak.org/guides#server-admin";
const adminBaseGuide = "https://www.keycloak.org/server-admin";

const keycloakHomepageURL = "https://www.keycloak.org";

export default {
  documentationUrl: adminGuide,
  clientsUrl: `${adminBaseGuide}/managing-clients`,
  clientScopesUrl: `${adminBaseGuide}/managing-clients#client_scopes`,
  realmRolesUrl: `${adminBaseGuide}/roles-and-groups`,
  usersUrl: `${adminBaseGuide}/managing-users`,
  groupsUrl: `${adminBaseGuide}/roles-and-groups#proc-managing-groups`,
  orgGroupsUrl: `${adminBaseGuide}/organizations#_managing_groups_`,
  sessionsUrl: `${adminBaseGuide}/managing-sessions`,
  eventsUrl: `${adminBaseGuide}/events`,
  realmSettingsUrl: `${adminBaseGuide}/configuring-realms`,
  authenticationUrl: `${adminBaseGuide}/authentication`,
  identityProvidersUrl: `${adminBaseGuide}/identity-brokering`,
  userFederationUrl: `${adminBaseGuide}/user-federation`,
  documentation: `${keycloakHomepageURL}/documentation`,
  guides: `${keycloakHomepageURL}/guides`,
  community: `${keycloakHomepageURL}/community`,
  blog: `${keycloakHomepageURL}/blog`,
  workflowsUrl: `${adminBaseGuide}/workflows`,
};
