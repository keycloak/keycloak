import type { RequestArgs } from "./resources/agent.js";
import { AttackDetection } from "./resources/attackDetection.js";
import { AuthenticationManagement } from "./resources/authenticationManagement.js";
import { Cache } from "./resources/cache.js";
import { ClientPolicies } from "./resources/clientPolicies.js";
import { Clients } from "./resources/clients.js";
import { ClientScopes } from "./resources/clientScopes.js";
import { Components } from "./resources/components.js";
import { Groups } from "./resources/groups.js";
import { IdentityProviders } from "./resources/identityProviders.js";
import { Realms } from "./resources/realms.js";
import { Organizations } from "./resources/organizations.js";
import { Workflows } from "./resources/workflows.js";
import { Roles } from "./resources/roles.js";
import { ServerInfo } from "./resources/serverInfo.js";
import { Ssf } from "./resources/ssf.js";
import { Users } from "./resources/users.js";
import { UserStorageProvider } from "./resources/userStorageProvider.js";
import { WhoAmI } from "./resources/whoAmI.js";
import { Credentials, getToken, Settings } from "./utils/auth.js";
import { defaultBaseUrl, defaultRealm } from "./utils/constants.js";
import { DecodedToken, decodeToken } from "./utils/decode.js";
import type { DpopAwareFetch, FetchLike } from "./utils/fetchWithError.js";

export type RequestOptions = Omit<RequestInit, "signal">;

export interface TokenProvider {
  getAccessToken: () => Promise<string | undefined>;
}

/** Connection fields shared by construct and {@link KeycloakAdminClient.setConfig}. */
export interface ConnectionConfigBase {
  baseUrl?: string;
  realmName?: string;
  requestOptions?: RequestOptions;
  requestArgOptions?: Pick<RequestArgs, "catchNotFound">;
  timeout?: number;
  /**
   * Enable experimental APIs (e.g., v2 API).
   * These APIs are not yet stable and may change without notice.
   * @default false
   */
  enableExperimentalApis?: boolean;
}

/**
 * When `F` is {@link DpopAwareFetch}, `fetch` is required so console clients cannot
 * compile with a bare `new KeycloakAdminClient<DpopAwareFetch>()` that falls back
 * to global `fetch` and skips DPoP. Plain {@link FetchLike} clients keep `fetch` optional.
 */
export type ConnectionConfig<F extends FetchLike = FetchLike> =
  ConnectionConfigBase &
    (F extends DpopAwareFetch
      ? {
          /**
           * DPoP-aware fetch used for Admin REST calls.
           * Pass `createKeycloakFetch(keycloak)` (or `asDpopAwareFetch(keycloak.fetch)`).
           */
          fetch: F;
        }
      : {
          /**
           * Custom fetch implementation used for Admin REST calls.
           * Pass `createKeycloakFetch(keycloak)` (or `keycloak.fetch`) to attach DPoP proofs.
           */
          fetch?: F;
        });

/** Partial connection update; `fetch` stays optional even for DPoP-aware clients. */
export type ConnectionConfigUpdate<F extends FetchLike = FetchLike> =
  ConnectionConfigBase & { fetch?: F };

const MIN_VALIDITY = 5; // in seconds

export class KeycloakAdminClient<F extends FetchLike = FetchLike> {
  // Resources
  public users: Users;
  public userStorageProvider: UserStorageProvider;
  public groups: Groups;
  public roles: Roles;
  public organizations: Organizations;
  public workflows: Workflows;
  public clients: Clients;
  public realms: Realms;
  public clientScopes: ClientScopes;
  public clientPolicies: ClientPolicies;
  public identityProviders: IdentityProviders;
  public components: Components;
  public serverInfo: ServerInfo;
  public whoAmI: WhoAmI;
  public attackDetection: AttackDetection;
  public authenticationManagement: AuthenticationManagement;
  public cache: Cache;
  public ssf: Ssf;

  // Members
  public baseUrl: string;
  public realmName: string;
  public scope?: string;
  public accessToken?: string;
  public refreshToken?: string;
  public timeout?: number;
  public enableExperimentalApis: boolean;

  #requestOptions?: RequestOptions;
  #globalRequestArgOptions?: Pick<RequestArgs, "catchNotFound">;
  #tokenProvider?: TokenProvider;
  #accessTokenDecoded?: DecodedToken;
  #refreshTokenDecoded?: DecodedToken;
  #credentials?: Credentials;
  #fetch?: F;

  // Tuple args make `fetch` required at the call site when F is DpopAwareFetch
  // (`new KeycloakAdminClient<DpopAwareFetch>()` without fetch is a type error).
  constructor(
    ...args: F extends DpopAwareFetch
      ? [connectionConfig: ConnectionConfig<F>]
      : [connectionConfig?: ConnectionConfig<F>]
  ) {
    const connectionConfig = args[0];
    this.baseUrl = connectionConfig?.baseUrl || defaultBaseUrl;
    this.realmName = connectionConfig?.realmName || defaultRealm;
    this.timeout = connectionConfig?.timeout;
    this.enableExperimentalApis =
      connectionConfig?.enableExperimentalApis ?? false;
    this.#requestOptions = connectionConfig?.requestOptions;
    this.#globalRequestArgOptions = connectionConfig?.requestArgOptions;
    // Resolve the default at request time so later global fetch stubs still apply.
    this.#fetch = connectionConfig?.fetch;

    // Resources still take the default KeycloakAdminClient type parameter.
    const client = this as KeycloakAdminClient;

    // Initialize resources
    this.users = new Users(client);
    this.userStorageProvider = new UserStorageProvider(client);
    this.groups = new Groups(client);
    this.roles = new Roles(client);
    this.organizations = new Organizations(client);
    this.workflows = new Workflows(client);
    this.clients = new Clients(client);
    this.realms = new Realms(client);
    this.clientScopes = new ClientScopes(client);
    this.clientPolicies = new ClientPolicies(client);
    this.identityProviders = new IdentityProviders(client);
    this.components = new Components(client);
    this.authenticationManagement = new AuthenticationManagement(client);
    this.serverInfo = new ServerInfo(client);
    this.whoAmI = new WhoAmI(client);
    this.attackDetection = new AttackDetection(client);
    this.cache = new Cache(client);
    this.ssf = new Ssf(client);
  }

  public async auth(credentials: Credentials) {
    const { accessToken, refreshToken } = await getToken(
      this.#getTokenSettings(credentials),
    );
    this.#credentials = credentials;
    this.setAccessToken(accessToken);
    this.setRefreshToken(refreshToken);
  }

  #getTokenSettings(credentials: Credentials): Settings {
    return {
      baseUrl: this.baseUrl,
      realmName: this.realmName,
      scope: this.scope,
      credentials,
      requestOptions: {
        ...this.#requestOptions,
        ...(this.timeout ? { signal: AbortSignal.timeout(this.timeout) } : {}),
      },
    };
  }

  public registerTokenProvider(provider: TokenProvider) {
    if (this.#tokenProvider) {
      throw new Error("An existing token provider was already registered.");
    }

    this.#tokenProvider = provider;
  }

  public setAccessToken(token: string) {
    this.accessToken = token;
    this.#accessTokenDecoded = decodeToken(token);
  }

  public setRefreshToken(token?: string) {
    this.refreshToken = token;
    this.#refreshTokenDecoded = token ? decodeToken(token) : undefined;
  }

  public async getAccessToken() {
    if (this.#tokenProvider) {
      return this.#tokenProvider.getAccessToken();
    }

    if (this.isTokenExpired()) {
      await this.#refreshAccessToken();
    }

    return this.accessToken;
  }

  async #refreshAccessToken() {
    if (!this.refreshToken || !this.#credentials) {
      throw new Error(
        "Cannot refresh token: missing refresh token or credentials",
      );
    }

    if (this.isRefreshTokenExpired()) {
      throw new Error("Cannot refresh token: refresh token has expired");
    }

    const { accessToken, refreshToken } = await getToken(
      this.#getTokenSettings({
        grantType: "refresh_token",
        clientId: this.#credentials.clientId,
        clientSecret: this.#credentials.clientSecret,
        refreshToken: this.refreshToken,
      }),
    );

    this.setAccessToken(accessToken);

    // The current refresh token remains valid if the response does not carry a new one.
    if (refreshToken) {
      this.setRefreshToken(refreshToken);
    }
  }

  public isTokenExpired(): boolean {
    return this.#isExpired(this.#accessTokenDecoded);
  }

  public isRefreshTokenExpired(): boolean {
    return this.#isExpired(this.#refreshTokenDecoded);
  }

  #isExpired(token?: DecodedToken): boolean {
    if (typeof token?.exp !== "number") {
      return false;
    }
    const expiresIn =
      token.exp - Math.ceil(new Date().getTime() / 1000) - MIN_VALIDITY;
    return expiresIn < 0;
  }

  public getRequestOptions() {
    return this.#requestOptions;
  }

  public getFetch(): F {
    // When F is the default FetchLike, falling back to global fetch is correct.
    // Console clients construct with a DpopAwareFetch and always pass it here.
    return (this.#fetch ?? fetch) as F;
  }

  public getGlobalRequestArgOptions():
    | Pick<RequestArgs, "catchNotFound">
    | undefined {
    return this.#globalRequestArgOptions;
  }

  /**
   * Updates connection settings. Omitted `requestOptions` and `fetch` keep their
   * previous values; pass a new value to replace them. Neither can be cleared
   * through this method once set.
   */
  public setConfig(connectionConfig: ConnectionConfigUpdate<F>) {
    if (
      typeof connectionConfig.baseUrl === "string" &&
      connectionConfig.baseUrl
    ) {
      this.baseUrl = connectionConfig.baseUrl;
    }

    if (
      typeof connectionConfig.realmName === "string" &&
      connectionConfig.realmName
    ) {
      this.realmName = connectionConfig.realmName;
    }
    if (connectionConfig.requestOptions !== undefined) {
      this.#requestOptions = connectionConfig.requestOptions;
    }
    if (connectionConfig.fetch !== undefined) {
      this.#fetch = connectionConfig.fetch;
    }
  }
}
