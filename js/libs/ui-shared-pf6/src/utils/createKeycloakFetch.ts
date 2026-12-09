import {
  asDpopAwareFetch,
  type DpopAwareFetch,
} from "@keycloak/keycloak-admin-client";
import type Keycloak from "keycloak-js";

type FetchArgs = {
  url: string | URL;
  init: RequestInit;
};

/** Fetch uppercases these methods before sending; DPoP proofs must match. */
const STANDARD_METHODS = new Set([
  "DELETE",
  "GET",
  "HEAD",
  "OPTIONS",
  "POST",
  "PUT",
]);

function normalizeMethod(method: string): string {
  const upper = method.toUpperCase();
  return STANDARD_METHODS.has(upper) ? upper : method;
}

function resolveSignal(
  init: RequestInit | undefined,
  request?: Request,
): AbortSignal | null | undefined {
  // `signal: undefined` and an omitted signal both inherit; only `null` clears.
  if (init?.signal !== undefined) {
    return init.signal;
  }
  return request?.signal;
}

/**
 * keycloak-js 26.2.5 builds DPoP proofs from `String(input)` and `init.method`,
 * so a `Request` becomes `"[object Request]"` / GET. Flatten Request inputs first.
 * Remove once https://github.com/keycloak/keycloak-js/issues/386 is fixed.
 */
function normalizeFetchArgs(
  input: RequestInfo | URL,
  init?: RequestInit,
): FetchArgs {
  if (!(input instanceof Request)) {
    const method =
      init?.method !== undefined ? normalizeMethod(init.method) : init?.method;
    return {
      url: input,
      init: method !== undefined ? { ...init, method } : { ...init },
    };
  }

  const method = normalizeMethod(init?.method ?? input.method);
  const headers = new Headers(init?.headers ?? input.headers);
  // Preserve an inherited body when init.body is null/undefined (native fetch
  // nullish inheritance), including GET/HEAD overrides so fetch still validates.
  const body = init?.body ?? input.body;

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
      signal: resolveSignal(init, input),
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

async function readStreamToArrayBuffer(
  stream: ReadableStream<Uint8Array>,
  signal?: AbortSignal | null,
): Promise<ArrayBuffer> {
  if (signal?.aborted) {
    void stream.cancel(signal.reason).catch(() => undefined);
    throw new DOMException("The operation was aborted.", "AbortError");
  }

  const reader = stream.getReader();
  const chunks: Uint8Array[] = [];
  let total = 0;

  const onAbort = () => {
    void reader.cancel(signal?.reason);
  };
  signal?.addEventListener("abort", onAbort);

  try {
    for (;;) {
      const { done, value } = await reader.read();
      if (done) {
        break;
      }
      chunks.push(value);
      total += value.byteLength;
    }
  } catch (error) {
    if (signal?.aborted) {
      throw new DOMException("The operation was aborted.", "AbortError");
    }
    throw error;
  } finally {
    signal?.removeEventListener("abort", onAbort);
  }

  const merged = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    merged.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return merged.buffer;
}

/**
 * Request bodies from `Request` inputs are one-shot streams. Buffer them so a
 * 401 retry can send the same payload instead of throwing TypeError.
 */
async function withReplayableBody(init: RequestInit): Promise<RequestInit> {
  if (!(init.body instanceof ReadableStream)) {
    return init;
  }

  const body = await readStreamToArrayBuffer(init.body, init.signal);
  // ArrayBuffer bodies do not need the stream-only `duplex` option.
  const rest = { ...init } as RequestInit & { duplex?: string };
  delete rest.duplex;
  return { ...rest, body };
}

/**
 * Wraps {@link Keycloak.fetch} so console requests stay DPoP-safe around known
 * keycloak-js 26.2.5 limitations. Drop the workarounds once the upstream fixes
 * ship:
 *
 * 1. Concurrent token refresh can leave `Authorization: Bearer …` stale before
 *    `keycloak.fetch` decides whether to attach a proof
 *    (https://github.com/keycloak/keycloak-js/issues/387).
 * 2. `#fetchWithDPoPProof` can bind the proof to one token value and then read a
 *    refreshed `this.token` for Authorization; retry once when the token changed
 *    during the first attempt (https://github.com/keycloak/keycloak-js/issues/387).
 * 3. `Request` inputs are flattened so proof URL/method match the real request
 *    (https://github.com/keycloak/keycloak-js/issues/386).
 * 4. Stream bodies from Request inputs are buffered so a 401 retry can replay them.
 */
export function createKeycloakFetch(keycloak: Keycloak): DpopAwareFetch {
  return asDpopAwareFetch(async (input, init) => {
    const { url, init: normalizedInit } = normalizeFetchArgs(input, init);
    const replayableInit = await withReplayableBody(normalizedInit);
    const tokenBefore = keycloak.token;
    const firstInit = withResyncedBearer(replayableInit, keycloak);
    const response = await keycloak.fetch(url, firstInit);

    // Only retry the token-race case: a genuine 401 with an unchanged token
    // should not be sent twice (https://github.com/keycloak/keycloak-js/issues/387).
    if (
      response.status !== 401 ||
      !keycloak.token ||
      keycloak.token === tokenBefore
    ) {
      return response;
    }

    // Retry once so a proof/Authorization mismatch from a concurrent refresh can recover.
    // Only Bearer console tokens are rewritten — leave explicit DPoP/other schemes alone.
    const retryHeaders = new Headers(replayableInit.headers);
    const authorization = retryHeaders.get("Authorization");
    if (authorization?.startsWith("Bearer ")) {
      retryHeaders.set("Authorization", `Bearer ${keycloak.token}`);
    }

    return keycloak.fetch(url, { ...replayableInit, headers: retryHeaders });
  });
}
