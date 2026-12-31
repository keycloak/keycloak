import KeycloakAdminClient from "@keycloak/keycloak-admin-client";
import type ClientRepresentation from "@keycloak/keycloak-admin-client/lib/defs/clientRepresentation.js";
import type ClientScopeRepresentation from "@keycloak/keycloak-admin-client/lib/defs/clientScopeRepresentation.js";
import type ComponentRepresentation from "@keycloak/keycloak-admin-client/lib/defs/componentRepresentation.js";
import type GroupRepresentation from "@keycloak/keycloak-admin-client/lib/defs/groupRepresentation.js";
import type IdentityProviderMapperRepresentation from "@keycloak/keycloak-admin-client/lib/defs/identityProviderMapperRepresentation.js";
import type OrganizationRepresentation from "@keycloak/keycloak-admin-client/lib/defs/organizationRepresentation.js";
import type PolicyRepresentation from "@keycloak/keycloak-admin-client/lib/defs/policyRepresentation.js";
import type ProtocolMapperRepresentation from "@keycloak/keycloak-admin-client/lib/defs/protocolMapperRepresentation.js";
import type ResourceRepresentation from "@keycloak/keycloak-admin-client/lib/defs/resourceRepresentation.js";
import type RealmRepresentation from "@keycloak/keycloak-admin-client/lib/defs/realmRepresentation.js";
import type RoleRepresentation from "@keycloak/keycloak-admin-client/lib/defs/roleRepresentation.js";
import type ScopeRepresentation from "@keycloak/keycloak-admin-client/lib/defs/scopeRepresentation.js";
import type { RoleMappingPayload } from "@keycloak/keycloak-admin-client/lib/defs/roleRepresentation.js";
import type { UserProfileConfig } from "@keycloak/keycloak-admin-client/lib/defs/userProfileMetadata.js";
import type UserRepresentation from "@keycloak/keycloak-admin-client/lib/defs/userRepresentation.js";
import {
  ADMIN_PASSWORD,
  ADMIN_USER,
  DEFAULT_REALM,
  SERVER_URL,
} from "./constants.ts";

class AdminClient {
  readonly #client = new KeycloakAdminClient({
    baseUrl: SERVER_URL,
    realmName: DEFAULT_REALM,
  });

  // Authenticates and refreshes tokens against master only, as the resource client switches realms temporarily.
  readonly #authClient = new KeycloakAdminClient({
    baseUrl: SERVER_URL,
    realmName: DEFAULT_REALM,
  });

  constructor() {
    this.#client.registerTokenProvider({
      getAccessToken: () => this.#authClient.getAccessToken(),
    });
  }

  #signedInAsAdmin = false;
  #pendingLogin?: Promise<void>;

  // Signs in once with the password grant, then relies on the client to refresh the access token.
  // A new sign-in happens only if the refresh fails, to avoid creating a session for every call.
  #login() {
    this.#pendingLogin ??= this.#ensureAdminToken().finally(() => {
      this.#pendingLogin = undefined;
    });
    return this.#pendingLogin;
  }

  async #ensureAdminToken() {
    if (this.#signedInAsAdmin) {
      try {
        await this.#authClient.getAccessToken();
        return;
      } catch {
        // The refresh token expired or was rejected, sign in again.
      }
    }

    await this.#authClient.auth({
      username: ADMIN_USER,
      password: ADMIN_PASSWORD,
      grantType: "password",
      clientId: "admin-cli",
    });
    this.#signedInAsAdmin = true;
  }

  async createRealm(realm: string, payload?: RealmRepresentation) {
    await this.#login();
    return await this.#client.realms.create({ realm, ...payload });
  }

  async updateRealm(realm: string, payload: RealmRepresentation) {
    await this.#login();
    await this.#client.realms.update({ realm }, payload);
  }

  async getRealm(realm: string) {
    await this.#login();
    return await this.#client.realms.findOne({ realm });
  }

  async deleteRealm(realm: string) {
    await this.#login();
    const foundRealm = await this.#client.realms.findOne({ realm });
    if (foundRealm) {
      await this.#client.realms.del({ realm });
    }
  }

  async createClient(
    client: ClientRepresentation & {
      realm?: string;
    },
  ) {
    await this.#login();
    return await this.#client.clients.create(client);
  }

  async getClient(clientName: string, realmName?: string) {
    await this.#login();
    return (
      await this.#client.clients.find({
        clientId: clientName,
        ...(realmName !== undefined && { realm: realmName }),
      })
    ).at(0);
  }

  async updateClient(
    clientName: string,
    payload: ClientRepresentation,
    realmName: string = this.#client.realmName,
  ) {
    const client = await this.getClient(clientName, realmName);
    if (!client?.id) {
      throw new Error(
        `Client ${clientName} was not found in realm ${realmName}`,
      );
    }
    await this.#client.clients.update(
      { id: client.id, realm: realmName },
      { ...client, ...payload },
    );
  }

  async deleteClient(
    clientName: string,
    realmName: string = this.#client.realmName,
  ) {
    const client = await this.getClient(clientName, realmName);
    if (client) {
      await this.#login();
      await this.#client.clients.del({ id: client.id!, realm: realmName });
    }
  }

  async createGroup(groupName: string, realm: string = this.#client.realmName) {
    await this.#login();
    return await this.#client.groups.create({ name: groupName, realm });
  }

  async createSubGroups(
    groups: string[],
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    let parentGroup = undefined;
    const createdGroups = [];
    for (const group of groups) {
      if (!parentGroup) {
        parentGroup = await this.#client.groups.create({ name: group, realm });
      } else {
        parentGroup = await this.#client.groups.createChildGroup(
          { id: parentGroup.id, realm },
          { name: group },
        );
      }
      createdGroups.push(parentGroup);
    }
    return createdGroups;
  }

  async deleteGroups(realm: string = this.#client.realmName) {
    await this.#login();
    const groups = await this.#client.groups.find({ realm });
    for (const group of groups) {
      await this.#client.groups.del({ id: group.id!, realm });
    }
  }

  async createUser(user: UserRepresentation & { realm?: string }) {
    await this.#login();

    const { id } = await this.#client.users.create(user);
    const createdUser = await this.#client.users.findOne({
      id,
      realm: user.realm || this.#client.realmName,
    });

    if (!createdUser) {
      throw new Error(
        "Unable to create user, created user could not be found.",
      );
    }

    return createdUser;
  }

  async updateUser(
    id: string,
    payload: UserRepresentation & { realm: string },
  ) {
    await this.#login();
    const { realm, ...rest } = payload;
    const user = await this.#client.users.findOne({ id, realm });
    return this.#client.users.update(
      { id, realm: realm || this.#client.realmName },
      { ...user, ...rest },
    );
  }

  async addUserToGroup(
    userId: string,
    groupId: string,
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    await this.#client.users.addToGroup({ id: userId, groupId, realm });
  }

  async addClientRoleToUser(
    userId: string,
    clientId: string,
    roleNames: string[],
    realmName: string = this.#client.realmName,
  ) {
    await this.#login();

    const client = await this.#client.clients.find({
      clientId,
      realm: realmName,
    });
    const clientRoles = await Promise.all(
      roleNames.map(
        async (roleName) =>
          (await this.#client.clients.findRole({
            id: client[0].id!,
            roleName: roleName,
            realm: realmName,
          })) as RoleMappingPayload,
      ),
    );
    await this.#client.users.addClientRoleMappings({
      id: userId,
      clientUniqueId: client[0].id!,
      roles: clientRoles,
      realm: realmName,
    });
  }

  async addRealmRoleToGroup(
    groupId: string,
    roleName: string,
    realmName: string = this.#client.realmName,
  ) {
    await this.#login();

    const realmRole = await this.#client.roles.findOneByName({
      name: roleName,
      realm: realmName,
    });

    await this.#client.groups.addRealmRoleMappings({
      id: groupId,
      roles: [realmRole as RoleMappingPayload],
      realm: realmName,
    });
  }

  async addRealmRoleToUser(
    userId: string,
    roleName: string,
    realmName: string = this.#client.realmName,
  ) {
    await this.#login();

    const realmRole = await this.#client.roles.findOneByName({
      name: roleName,
      realm: realmName,
    });

    await this.#client.users.addRealmRoleMappings({
      id: userId,
      roles: [realmRole as RoleMappingPayload],
      realm: realmName,
    });
  }

  async deleteUser(
    username: string,
    realm: string = this.#client.realmName,
    ignoreNonExisting: boolean = false,
  ) {
    await this.#login();
    const foundUsers = await this.#client.users.find({ username, realm });
    if (foundUsers.length == 0) {
      if (ignoreNonExisting) {
        return;
      } else {
        throw new Error(`User not found: ${username}`);
      }
    }

    await this.#client.users.del({ id: foundUsers[0].id!, realm });
  }

  async logoutUserSessions(
    userId: string,
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    await this.#client.users.logout({ id: userId, realm });
  }

  async listUserSessions(
    userId: string,
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    return await this.#client.users.listSessions({ id: userId, realm });
  }

  async createClientScope(
    scope: ClientScopeRepresentation & { realm?: string },
  ) {
    await this.#login();
    return await this.#client.clientScopes.create(scope);
  }

  async addRealmDefaultClientScope(
    id: string,
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    await this.#client.clientScopes.addDefaultClientScope({ id, realm });
  }

  async addDefaultClientScopeInClient(
    clientScopeName: string,
    clientId: string,
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    const scope = await this.#client.clientScopes.findOneByName({
      realm,
      name: clientScopeName,
    });
    const client = await this.#client.clients.find({
      clientId: clientId,
      realm,
    });
    return await this.#client.clients.addDefaultClientScope({
      realm,
      id: client[0]?.id!,
      clientScopeId: scope?.id!,
    });
  }

  async addUserProfile(realm: string, userProfile: UserProfileConfig) {
    await this.#login();
    const currentProfile = await this.#client.users.getProfile({ realm });
    await this.#client.users.updateProfile({
      groups: [...(userProfile.groups || []), ...(currentProfile.groups || [])],
      attributes: [
        ...(userProfile.attributes || []),
        ...(currentProfile.attributes || []),
      ],
      realm,
    });
  }

  async createRealmRole(payload: RoleRepresentation & { realm?: string }) {
    await this.#login();

    return await this.#client.roles.create(payload);
  }

  async createClientRole(
    id: string,
    payload: RoleRepresentation & { realm?: string },
  ) {
    await this.#login();

    return await this.#client.clients.createRole({
      id,
      ...payload,
    });
  }

  async addCompositeRole(
    parentRoleId: string,
    child: RoleRepresentation,
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    await this.#client.roles.createComposite({ roleId: parentRoleId, realm }, [
      child,
    ]);
  }

  // Adds the composite through the endpoint that addresses the role by name, which is recorded below the name path.
  async addCompositeRoleByName(
    clientUuid: string,
    parentName: string,
    child: RoleRepresentation,
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    const accessToken = await this.#authClient.getAccessToken();
    const response = await fetch(
      `${SERVER_URL}/admin/realms/${realm}/clients/${clientUuid}/roles/${encodeURIComponent(parentName)}/composites`,
      {
        method: "POST",
        headers: {
          Authorization: `Bearer ${accessToken}`,
          "Content-Type": "application/json",
        },
        body: JSON.stringify([child]),
      },
    );
    if (!response.ok) {
      throw new Error(`Adding the composite failed: ${response.status}`);
    }
  }

  // Removes role mappings through the endpoint the Admin Console uses, which records the events below its own path.
  async deleteRoleMappingsInBulk(
    type: string,
    id: string,
    roles: RoleRepresentation[],
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    const accessToken = await this.#authClient.getAccessToken();
    const response = await fetch(
      `${SERVER_URL}/admin/realms/${realm}/ui-ext/role-mapping-delete/${type}/${id}`,
      {
        method: "POST",
        headers: {
          Authorization: `Bearer ${accessToken}`,
          "Content-Type": "application/json",
        },
        body: JSON.stringify(
          roles.map((role) => ({ roleId: role.id, roleName: role.name })),
        ),
      },
    );
    if (!response.ok) {
      throw new Error(`Deleting the role mappings failed: ${response.status}`);
    }
  }

  async getRealmRole(name: string, realm: string = this.#client.realmName) {
    await this.#login();
    return await this.#client.roles.findOneByName({ name, realm });
  }

  async updateRealmRoleById(
    id: string,
    payload: RoleRepresentation,
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    await this.#client.roles.updateById({ id, realm }, payload);
  }

  async getClientRole(
    clientUuid: string,
    roleName: string,
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    return await this.#client.clients.findRole({
      id: clientUuid,
      roleName,
      realm,
    });
  }

  async addClientProtocolMapper(
    clientUuid: string,
    mapper: ProtocolMapperRepresentation,
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    await this.#client.clients.addProtocolMapper(
      { id: clientUuid, realm },
      mapper,
    );
  }

  async addClientScopeProtocolMapper(
    clientScopeId: string,
    mapper: ProtocolMapperRepresentation,
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    await this.#client.clientScopes.addProtocolMapper(
      { id: clientScopeId, realm },
      mapper,
    );
  }

  async createIdentityProviderMapper(
    alias: string,
    mapper: IdentityProviderMapperRepresentation,
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    await this.#client.identityProviders.createMapper({
      alias,
      realm,
      identityProviderMapper: mapper,
    });
  }

  async addRealmScopeMappingsToClientScope(
    clientScopeName: string,
    roleNames: string[],
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    const scope = await this.#client.clientScopes.findOneByName({
      name: clientScopeName,
      realm,
    });
    if (!scope?.id) {
      throw new Error(`Client scope not found: ${clientScopeName}`);
    }
    const roles = await Promise.all(
      roleNames.map(async (name) => {
        const role = await this.#client.roles.findOneByName({ name, realm });
        if (!role) {
          throw new Error(`Realm role not found: ${name}`);
        }
        return role;
      }),
    );
    await this.#client.clientScopes.addRealmScopeMappings(
      { id: scope.id, realm },
      roles,
    );
  }

  async addClientScopeMappingsToClientScope(
    clientScopeName: string,
    clientId: string,
    roleNames: string[],
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    const scope = await this.#client.clientScopes.findOneByName({
      name: clientScopeName,
      realm,
    });
    if (!scope?.id) {
      throw new Error(`Client scope not found: ${clientScopeName}`);
    }
    const client = await this.getClient(clientId, realm);
    if (!client?.id) {
      throw new Error(`Client not found: ${clientId}`);
    }
    const roles = await Promise.all(
      roleNames.map(async (roleName) => {
        const role = await this.#client.clients.findRole({
          id: client.id!,
          roleName,
          realm,
        });
        if (!role) {
          throw new Error(`Client role not found: ${clientId}/${roleName}`);
        }
        return role;
      }),
    );
    await this.#client.clientScopes.addClientScopeMappings(
      { id: scope.id, client: client.id, realm },
      roles,
    );
  }

  async createClientPolicy(
    name: string,
    description: string,
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    const { policies } = await this.#client.clientPolicies.listPolicies({
      realm,
    });
    return await this.#client.clientPolicies.updatePolicy({
      realm,
      policies: [...policies!, { name, description }],
    });
  }

  async deleteClientPolicy(
    name: string,
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    const { policies } = await this.#client.clientPolicies.listPolicies({
      realm,
    });
    return await this.#client.clientPolicies.updatePolicy({
      realm,
      policies: [...policies!.filter((policy) => policy.name !== name)],
    });
  }

  async createClientProfile(
    name: string,
    description: string,
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    const { profiles } = await this.#client.clientPolicies.listProfiles({
      realm,
    });
    return await this.#client.clientPolicies.createProfiles({
      realm,
      profiles: [...profiles!, { name, description }],
    });
  }

  async deleteRealmRole(name: string, realm: string = this.#client.realmName) {
    await this.#login();
    return await this.#client.roles.delByName({ name, realm });
  }

  async createIdentityProvider(
    idpDisplayName: string,
    alias: string,
    realm: string = this.#client.realmName,
    config: Record<string, string> = {},
  ) {
    await this.#login();
    const identityProviders =
      (await this.#client.serverInfo.find({ realm })).identityProviders || [];
    const idp = identityProviders.find(({ name }) => name === idpDisplayName);
    await this.#client.identityProviders.create({
      realm,
      providerId: idp?.id!,
      displayName: idpDisplayName,
      alias: alias,
      config,
    });
  }

  async isFeatureEnabled(
    featureName: string,
    realm: string = this.#client.realmName,
  ): Promise<boolean> {
    await this.#login();
    const features = (await this.#client.serverInfo.find({ realm })).features;
    const normalizeServerFeatureName = (name?: string) =>
      name?.replace(/_V\d+$/, "");

    return (
      features?.some(
        (feature) =>
          feature.enabled &&
          (feature.name === featureName ||
            normalizeServerFeatureName(feature.name) === featureName),
      ) ?? false
    );
  }

  async getIdentityProvider(
    idpAlias: string,
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    return await this.#client.identityProviders.findOne({
      alias: idpAlias,
      realm,
    });
  }

  async isAdminV3ThemeAvailable(
    realm: string = this.#client.realmName,
  ): Promise<boolean> {
    await this.#login();
    const serverInfo = await this.#client.serverInfo.find({ realm });
    const adminV3Enabled =
      serverInfo.features?.some(
        (feature) => feature.enabled && feature.name === "ADMIN_V3",
      ) ?? false;
    const v3Theme = serverInfo.themes?.admin.find(
      (theme) => theme.name === "keycloak.v3",
    );

    return adminV3Enabled && v3Theme !== undefined;
  }

  async isGermanThemeLocalizationAvailable(
    realm: string = this.#client.realmName,
  ): Promise<boolean> {
    await this.#login();
    const serverInfo = await this.#client.serverInfo.find({ realm });
    const v3Theme = serverInfo.themes?.admin.find(
      (theme) => theme.name === "keycloak.v3",
    );

    return v3Theme?.locales?.includes("de") ?? false;
  }

  async deleteIdentityProvider(
    idpAlias: string,
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    await this.#client.identityProviders.del({
      alias: idpAlias,
      realm,
    });
  }

  async addLocalizationText(
    locale: string,
    key: string,
    value: string,
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    await this.#client.realms.addLocalization(
      { realm, selectedLocale: locale, key: key },
      value,
    );
  }

  async getLocalizationTexts(
    locale: string,
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    return await this.#client.realms.getRealmLocalizationTexts({
      realm,
      selectedLocale: locale,
    });
  }

  async removeAllLocalizationTexts(realm: string = this.#client.realmName) {
    await this.#login();
    const localesWithTexts = await this.#client.realms.getRealmSpecificLocales({
      realm,
    });
    await Promise.all(
      localesWithTexts.map((locale) =>
        this.#client.realms.deleteRealmLocalizationTexts({
          realm,
          selectedLocale: locale,
        }),
      ),
    );
  }

  async createOrganization(
    org: OrganizationRepresentation & { realm?: string },
  ) {
    await this.#login();
    return await this.#client.organizations.create(org);
  }

  async deleteOrganization(
    name: string,
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    const found = await this.#client.organizations.find({
      search: name,
      realm,
    });
    if (found.length !== 0) {
      await this.#client.organizations.delById({ id: found[0].id!, realm });
    }
  }

  async #withRealm<T>(realm: string, fn: () => Promise<T>): Promise<T> {
    const savedRealm = this.#client.realmName;
    this.#client.realmName = realm;
    try {
      return await fn();
    } finally {
      this.#client.realmName = savedRealm;
    }
  }

  async #findOrgId(orgName: string): Promise<string> {
    const found = await this.#client.organizations.find({ search: orgName });
    if (found.length === 0)
      throw new Error(`Organization not found: ${orgName}`);
    return found[0].id!;
  }

  async addOrgMember(
    orgName: string,
    userId: string,
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    await this.#withRealm(realm, async () => {
      const orgId = await this.#findOrgId(orgName);
      await this.#client.organizations.addMember({ orgId, userId });
    });
  }

  async linkIdpToOrganization(
    orgName: string,
    alias: string,
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    await this.#withRealm(realm, async () => {
      const orgId = await this.#findOrgId(orgName);
      await this.#client.organizations.linkIdp({ orgId, alias });
    });
  }

  async addOrgGroupMember(
    orgName: string,
    groupId: string,
    userId: string,
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    await this.#withRealm(realm, async () => {
      const orgId = await this.#findOrgId(orgName);
      await this.#client.organizations
        .groups(orgId)
        .addMemberToOrgGroup({ groupId, userId });
    });
  }

  async createOrgChildGroup(
    orgName: string,
    parentId: string,
    groupName: string,
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    return this.#withRealm(realm, async () => {
      const orgId = await this.#findOrgId(orgName);
      return this.#client.organizations
        .groups(orgId)
        .createChildGroup({ id: parentId }, { name: groupName });
    });
  }

  async updateOrgGroup(
    orgName: string,
    groupId: string,
    group: GroupRepresentation,
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    await this.#withRealm(realm, async () => {
      const orgId = await this.#findOrgId(orgName);
      await this.#client.organizations
        .groups(orgId)
        .update({ id: groupId }, group);
    });
  }

  async createOrgGroup(
    orgName: string,
    groupName: string,
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    return this.#withRealm(realm, async () => {
      const orgId = await this.#findOrgId(orgName);
      return this.#client.organizations
        .groups(orgId)
        .create({ name: groupName });
    });
  }

  async createOrgSubGroups(
    orgName: string,
    groups: string[],
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    return this.#withRealm(realm, async () => {
      const orgId = await this.#findOrgId(orgName);
      const groupsResource = this.#client.organizations.groups(orgId);
      let parentGroup: { id: string } | undefined;
      const createdGroups: { id: string }[] = [];
      for (const group of groups) {
        if (!parentGroup) {
          parentGroup = await groupsResource.create({ name: group });
        } else {
          parentGroup = await groupsResource.createChildGroup(
            { id: parentGroup.id },
            { name: group },
          );
        }
        createdGroups.push(parentGroup);
      }
      return createdGroups;
    });
  }

  async deleteOrgGroups(
    orgName: string,
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    await this.#withRealm(realm, async () => {
      const orgId = await this.#findOrgId(orgName);
      const groupsResource = this.#client.organizations.groups(orgId);
      const groups = await groupsResource.find({});
      for (const group of groups) {
        await groupsResource.del({ id: group.id! });
      }
    });
  }

  async addUserToOrgGroup(
    userId: string,
    groupId: string,
    orgName: string,
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    await this.#withRealm(realm, async () => {
      const orgId = await this.#findOrgId(orgName);
      await this.#client.organizations
        .groups(orgId)
        .addMemberToOrgGroup({ groupId, userId });
    });
  }

  async copyFlow(
    name: string,
    newName: string,
    realmName: string = this.#client.realmName,
  ) {
    await this.#login();
    await this.#client.authenticationManagement.copyFlow({
      flow: name,
      newName: newName,
      realm: realmName,
    });
  }

  async deleteAllTokens(realm: string = this.#client.realmName) {
    await this.#login();
    const tokens = await this.#client.realms.getClientsInitialAccess({ realm });
    for (const token of tokens) {
      await this.#client.realms.delClientsInitialAccess({
        realm: realm,
        id: token.id!,
      });
    }
  }

  async addKeyProvider(
    name: string,
    active: boolean,
    enabled: boolean,
    providerType: string,
    realm: string = this.#client.realmName,
  ) {
    await this.#login();
    await this.#client.components.create({
      realm,
      name,
      config: {
        enabled: [`${enabled}`],
        active: [`${active}`],
        priority: ["0"],
      },
      providerId: providerType,
      providerType: "org.keycloak.keys.KeyProvider",
    });
  }

  async createUserFederation(
    realmName: string,
    federatedIdentity: ComponentRepresentation,
  ) {
    await this.#login();
    const realm = await this.#client.realms.findOne({
      realm: realmName,
    });
    if (!realm) {
      throw new Error(`Realm ${realmName} not found`);
    }

    await this.#client.components.create({
      realm: realmName,
      parentId: realm.id,
      providerType: "org.keycloak.storage.UserStorageProvider",
      ...federatedIdentity,
    });
  }

  async #getPermissionClient(realm: string = this.#client.realmName) {
    const clients = await this.#client.clients.find({
      realm,
      clientId: "admin-permissions",
    });
    if (clients.length === 0)
      throw new Error("Client admin-permissions not found");
    return clients[0];
  }

  async createPermission({
    realm,
    ...permission
  }: PolicyRepresentation & { realm?: string }) {
    await this.#login();
    const client = await this.#getPermissionClient(realm);
    await this.#client.clients.createPermission(
      { id: client.id!, type: "scope", realm },
      permission,
    );
  }

  async createUserPolicy({
    username,
    realm,
    ...policy
  }: PolicyRepresentation & { realm?: string; username: string }) {
    await this.#login();
    const user = await this.#client.users.find({ username, realm });
    if (user.length === 0) {
      throw new Error(`User ${username} not found`);
    }
    const client = await this.#getPermissionClient(realm);
    return this.#client.clients.createPolicy(
      { id: client.id!, type: policy.type!, realm },
      {
        users: [user[0].id!],
        ...policy,
      },
    );
  }

  async createResource(
    clientId: string,
    resource: ResourceRepresentation & { realm?: string },
  ) {
    await this.#login();
    const { realm = this.#client.realmName, ...payload } = resource;

    const client = (await this.#client.clients.find({ clientId, realm }))[0];

    // eslint-disable-next-line @typescript-eslint/no-unnecessary-condition -- find()[0] is undefined when client does not exist
    if (!client?.id) {
      throw new Error(`Client ${clientId} not found in realm ${realm}`);
    }

    return await this.#client.clients.createResource(
      { id: client.id, realm },
      payload,
    );
  }

  async deleteResource(
    clientId: string,
    resource: { name: string; realm?: string },
  ) {
    await this.#login();
    const { realm = this.#client.realmName, name } = resource;

    const client = (await this.#client.clients.find({ clientId, realm }))[0];

    // eslint-disable-next-line @typescript-eslint/no-unnecessary-condition -- find()[0] is undefined when client does not exist
    if (!client?.id) {
      throw new Error(`Client ${clientId} not found in realm ${realm}`);
    }

    const resources = await this.#client.clients.listResources({
      id: client.id,
      realm,
      name,
    });

    const foundResource = resources.find((r) => r.name === name);

    if (foundResource?._id) {
      await this.#client.clients.delResource({
        id: client.id,
        realm,
        resourceId: foundResource._id,
      });
    }
  }

  async #findClientByClientId(clientId: string, realm: string) {
    const client = (await this.#client.clients.find({ clientId, realm }))[0];

    // eslint-disable-next-line @typescript-eslint/no-unnecessary-condition -- find()[0] is undefined when client does not exist
    if (!client?.id) {
      throw new Error(`Client ${clientId} not found in realm ${realm}`);
    }

    return client;
  }

  async createAuthorizationScope(
    clientId: string,
    scope: ScopeRepresentation & { realm?: string },
  ) {
    await this.#login();
    const { realm = this.#client.realmName, ...payload } = scope;
    const client = await this.#findClientByClientId(clientId, realm);

    return await this.#client.clients.createAuthorizationScope(
      { id: client.id!, realm },
      payload,
    );
  }

  async createAuthzPolicy(
    clientId: string,
    policy: PolicyRepresentation & { realm?: string },
  ) {
    await this.#login();
    const { realm = this.#client.realmName, ...payload } = policy;
    const client = await this.#findClientByClientId(clientId, realm);

    return await this.#client.clients.createPolicy(
      { id: client.id!, type: payload.type!, realm },
      payload,
    );
  }

  async createAuthzPermission(
    clientId: string,
    permission: PolicyRepresentation & { realm?: string },
  ) {
    await this.#login();
    const { realm = this.#client.realmName, ...payload } = permission;
    const client = await this.#findClientByClientId(clientId, realm);

    return await this.#client.clients.createPermission(
      { id: client.id!, type: payload.type!, realm },
      payload,
    );
  }

  async findUserByUsername(
    realm: string,
    username: string,
  ): Promise<UserRepresentation> {
    await this.#login();

    const users = await this.#client.users.find({
      realm,
      username,
      exact: true,
      max: 1,
    });

    return users[0];
  }

  async createWorkflowAsYaml(realm: string, yaml: string): Promise<void> {
    await this.#login();
    await this.#client.workflows.createAsYaml({ realm, yaml });
  }

  async deleteWorkflow(realm: string, id: string): Promise<void> {
    await this.#login();
    await this.#client.workflows.delById({ realm, id });
  }
}

const adminClient = new AdminClient();

export default adminClient;
