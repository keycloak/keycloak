import {
  type AuthenticationProvider,
  type RequestInformation,
  type RequestOption,
} from "@microsoft/kiota-abstractions";
import {
  FetchRequestAdapter,
  HttpClient,
  MiddlewareFactory,
  type Middleware,
} from "@microsoft/kiota-http-fetchlibrary";

import type { KeycloakAdminClient } from "../client.js";
import { createAdminClient } from "../generated/adminClient.js";
import type { V2RequestBuilder } from "../generated/admin/api/item/clients/v2/index.js";
import {
  NetworkError,
  getErrorMessage,
  parseResponse,
} from "../utils/fetchWithError.js";

// Re-export types for convenience
export type {
  OIDCClientRepresentation,
  SAMLClientRepresentation,
} from "../generated/models/index.js";

export type ClientRepresentationV2 =
  | import("../generated/models/index.js").OIDCClientRepresentation
  | import("../generated/models/index.js").SAMLClientRepresentation;

/**
 * Authentication provider for Keycloak Admin Client that adds Bearer token to requests.
 */
class KeycloakAuthProvider implements AuthenticationProvider {
  #getAccessToken: () => Promise<string | undefined>;

  constructor(getAccessToken: () => Promise<string | undefined>) {
    this.#getAccessToken = getAccessToken;
  }

  async authenticateRequest(request: RequestInformation): Promise<void> {
    const token = await this.#getAccessToken();
    if (token) {
      request.headers.add("Authorization", `Bearer ${token}`);
    }
  }
}

/**
 * Reports failed responses as a {@link NetworkError}, as the other resources do, instead of
 * the deserialized problem details object that Kiota would otherwise throw.
 * It runs before the retry and redirect handlers, so it only sees the final response.
 */
class NetworkErrorHandler implements Middleware {
  next: Middleware | undefined;

  async execute(
    url: string,
    requestInit: RequestInit,
    requestOptions?: Record<string, RequestOption>,
  ): Promise<Response> {
    const response = await this.next!.execute(url, requestInit, requestOptions);
    if (response.status < 400) {
      return response;
    }
    const responseData = await parseResponse(response);
    throw new NetworkError(getErrorMessage(responseData), {
      response,
      responseData,
    });
  }
}

/**
 * Creates a clients v2 endpoint configured with the KeycloakAdminClient's
 * base URL, access token, and realm.
 */
function createClientsV2Endpoint(
  client: KeycloakAdminClient,
): V2RequestBuilder {
  const authProvider = new KeycloakAuthProvider(() => client.getAccessToken());
  const fetchImpl = client.getFetch();
  const httpClient = new HttpClient(
    undefined,
    new NetworkErrorHandler(),
    ...MiddlewareFactory.getDefaultMiddlewares(
      fetchImpl === fetch
        ? undefined
        : (request, init) => fetchImpl(request, init),
    ),
  );
  const adapter = new FetchRequestAdapter(
    authProvider,
    undefined,
    undefined,
    httpClient,
  );
  adapter.baseUrl = client.baseUrl;

  const adminClient = createAdminClient(adapter);
  return adminClient.admin.api.byRealmName(client.realmName).clients.v2;
}

/**
 * Clients v2 API resource.
 * Provides access to the new versioned clients API using the configured realm.
 */
export class ClientsV2 {
  #client: KeycloakAdminClient;

  constructor(client: KeycloakAdminClient) {
    this.#client = client;
  }

  /**
   * Get the clients v2 endpoint for the currently configured realm.
   * Returns a fluent API builder for client operations.
   *
   * @returns The clients v2 endpoint
   */
  api(): V2RequestBuilder {
    return createClientsV2Endpoint(this.#client);
  }
}
