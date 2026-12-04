import {
  asDpopAwareFetch,
  type DpopAwareFetch,
} from "@keycloak/keycloak-admin-client";
import type Keycloak from "keycloak-js";

type FetchArgs = {
  url: string | URL;
  init: RequestInit;
};

/**
 * keycloak-js 26.2.5 builds DPoP proofs from `String(input)` and `init.method`,
 * so a `Request` becomes `"[object Request]"` / GET. Flatten Request inputs first.
 */
function normalizeFetchArgs(
  input: RequestInfo | URL,
  init?: RequestInit,
): FetchArgs {
  if (!(input instanceof Request)) {
    return { url: input, init: { ...init } };
  }

  const method = init?.method ?? input.method;
  const headers = new Headers(init?.headers ?? input.headers);
  const body =
    init?.body ??
    (method === "GET" || method === "HEAD" ? undefined : input.body);

  return {
    url: input.url,
    init: {
      method,
      headers,
      body,
      referrer: init?.referrer ?? input.referrer,
      referrerPolicy: init?.referrerPolicy ?? input.referrerPolicy,
      mode: init?.mode ?? input.mode,
      credentials: init?.credentials ?? input.credentials,
      cache: init?.cache ?? input.cache,
      redirect: init?.redirect ?? input.redirect,
      integrity: init?.integrity ?? input.integrity,
      keepalive: init?.keepalive ?? input.keepalive,
      signal: init?.signal ?? input.signal,
      // Required when forwarding a Request body stream through fetch().
      ...(body instanceof ReadableStream ? { duplex: "half" as const } : {}),
    },
  };
}

/**
 * keycloak-js only upgrades `Authorization: Bearer ${keycloak.token}` to DPoP.
 * Re-sync a stale Bearer header to the current token. Non-Bearer schemes are left alone.
 */
function resyncBearerAuthorization(headers: Headers, keycloak: Keycloak) {
  const authorization = headers.get("Authorization");
  if (
    keycloak.token &&
    authorization?.startsWith("Bearer ") &&
    authorization !== `Bearer ${keycloak.token}`
  ) {
    headers.set("Authorization", `Bearer ${keycloak.token}`);
  }
}

function withResyncedBearer(
  init: RequestInit,
  keycloak: Keycloak,
): RequestInit {
  const headers = new Headers(init.headers);
  resyncBearerAuthorization(headers, keycloak);
  return { ...init, headers };
}

/**
 * Request bodies from `Request` inputs are one-shot streams. Buffer them so a
 * 401 retry can send the same payload instead of throwing TypeError.
 */
async function withReplayableBody(init: RequestInit): Promise<RequestInit> {
  if (!(init.body instanceof ReadableStream)) {
    return init;
  }

  const body = await new Response(init.body).arrayBuffer();
  // ArrayBuffer bodies do not need the stream-only `duplex` option.
  const rest = { ...init } as RequestInit & { duplex?: string };
  delete rest.duplex;
  return { ...rest, body };
}

/**
 * Wraps {@link Keycloak.fetch} so console requests stay DPoP-safe around known
 * keycloak-js 26.2.5 limitations:
 *
 * 1. Concurrent token refresh can leave `Authorization: Bearer …` stale before
 *    `keycloak.fetch` decides whether to attach a proof.
 * 2. `#fetchWithDPoPProof` can bind the proof to one token value and then read a
 *    refreshed `this.token` for Authorization; retry once with a fresh Bearer.
 * 3. `Request` inputs are flattened so proof URL/method match the real request.
 * 4. Stream bodies from Request inputs are buffered so a 401 retry can replay them.
 */
export function createKeycloakFetch(keycloak: Keycloak): DpopAwareFetch {
  return asDpopAwareFetch(async (input, init) => {
    const { url, init: normalizedInit } = normalizeFetchArgs(input, init);
    const replayableInit = await withReplayableBody(normalizedInit);
    const firstInit = withResyncedBearer(replayableInit, keycloak);
    const response = await keycloak.fetch(url, firstInit);

    if (response.status !== 401 || !keycloak.token) {
      return response;
    }

    // Retry once so a proof/Authorization mismatch from a concurrent refresh can recover.
    const retryHeaders = new Headers(replayableInit.headers);
    const authorization = retryHeaders.get("Authorization");
    if (
      authorization?.startsWith("Bearer ") ||
      authorization?.startsWith("DPoP ")
    ) {
      retryHeaders.set("Authorization", `Bearer ${keycloak.token}`);
    }

    return keycloak.fetch(url, { ...replayableInit, headers: retryHeaders });
  });
}
