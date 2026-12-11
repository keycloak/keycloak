import {
  fetchWithError as fetchWithErrorBase,
  type DpopAwareFetch,
} from "@keycloak/keycloak-admin-client";

/**
 * Admin Console authenticated fetch. Requires a {@link DpopAwareFetch} so callers
 * cannot omit the transport and fall back to global `fetch` (which skips DPoP).
 */
export function fetchWithError(
  input: RequestInfo | URL,
  init: RequestInit | undefined,
  fetchImpl: DpopAwareFetch,
) {
  return fetchWithErrorBase(input, init, fetchImpl);
}
