import type { DpopAwareFetch } from "@keycloak/keycloak-admin-client";
import { describe, expect, it, vi } from "vitest";
import type Keycloak from "keycloak-js";
import { createKeycloakFetch } from "./createKeycloakFetch";

describe("createKeycloakFetch", () => {
  it("returns a DpopAwareFetch that is not assignable from global fetch at the type level", () => {
    const keycloak = {
      token: "token",
      fetch: vi.fn().mockResolvedValue(new Response("{}")),
    } as unknown as Keycloak;

    const fetchImpl: DpopAwareFetch = createKeycloakFetch(keycloak);
    expect(typeof fetchImpl).toBe("function");

    // @ts-expect-error global fetch is not DpopAwareFetch
    const _notDpop: DpopAwareFetch = fetch;
    void _notDpop;
  });

  it("resyncs a stale Bearer token to the current keycloak token before fetch", async () => {
    const response = new Response("{}");
    const keycloakFetch = vi.fn().mockResolvedValue(response);
    const keycloak = {
      token: "current-token",
      fetch: keycloakFetch,
    } as unknown as Keycloak;

    const fetchImpl = createKeycloakFetch(keycloak);
    await fetchImpl("http://example.test/admin", {
      headers: { Authorization: "Bearer stale-token" },
    });

    expect(keycloakFetch).toHaveBeenCalledOnce();
    const [, init] = keycloakFetch.mock.calls[0];
    expect(new Headers(init.headers).get("Authorization")).toBe(
      "Bearer current-token",
    );
  });

  it("does not add Authorization when the request had none", async () => {
    const response = new Response("{}");
    const keycloakFetch = vi.fn().mockResolvedValue(response);
    const keycloak = {
      token: "current-token",
      fetch: keycloakFetch,
    } as unknown as Keycloak;

    const fetchImpl = createKeycloakFetch(keycloak);
    await fetchImpl("http://example.test/public");

    const [, init] = keycloakFetch.mock.calls[0];
    expect(new Headers(init?.headers).has("Authorization")).toBe(false);
  });

  it("does not rewrite a non-Bearer Authorization header on the first attempt", async () => {
    const response = new Response("{}");
    const keycloakFetch = vi.fn().mockResolvedValue(response);
    const keycloak = {
      token: "current-token",
      fetch: keycloakFetch,
    } as unknown as Keycloak;

    const fetchImpl = createKeycloakFetch(keycloak);
    await fetchImpl("http://example.test/admin", {
      headers: { Authorization: "DPoP other-token" },
    });

    const [, init] = keycloakFetch.mock.calls[0];
    expect(new Headers(init.headers).get("Authorization")).toBe(
      "DPoP other-token",
    );
  });

  it("flattens a POST Request so keycloak.fetch receives URL and method", async () => {
    const response = new Response("{}");
    const keycloakFetch = vi.fn().mockResolvedValue(response);
    const keycloak = {
      token: "current-token",
      fetch: keycloakFetch,
    } as unknown as Keycloak;

    const fetchImpl = createKeycloakFetch(keycloak);
    const request = new Request("http://example.test/admin/resources", {
      method: "POST",
      headers: {
        Authorization: "Bearer current-token",
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ name: "resource" }),
    });

    await fetchImpl(request);

    expect(keycloakFetch).toHaveBeenCalledOnce();
    const [url, init] = keycloakFetch.mock.calls[0];
    expect(url).toBe("http://example.test/admin/resources");
    expect(init.method).toBe("POST");
    expect(new Headers(init.headers).get("Authorization")).toBe(
      "Bearer current-token",
    );
    expect(new Headers(init.headers).get("Content-Type")).toBe(
      "application/json",
    );
  });

  it("retries once on 401 when the token changed during the first attempt", async () => {
    const unauthorized = new Response("unauthorized", { status: 401 });
    const ok = new Response("{}");
    let token = "stale-token";
    const keycloakFetch = vi.fn().mockImplementation(async () => {
      token = "refreshed-token";
      return keycloakFetch.mock.calls.length === 1 ? unauthorized : ok;
    });
    const keycloak = {
      get token() {
        return token;
      },
      fetch: keycloakFetch,
    } as unknown as Keycloak;

    const fetchImpl = createKeycloakFetch(keycloak);
    const response = await fetchImpl("http://example.test/admin", {
      method: "POST",
      headers: { Authorization: "Bearer stale-token" },
      body: "{}",
    });

    expect(response.status).toBe(200);
    expect(keycloakFetch).toHaveBeenCalledTimes(2);
    const [, retryInit] = keycloakFetch.mock.calls[1];
    expect(new Headers(retryInit.headers).get("Authorization")).toBe(
      "Bearer refreshed-token",
    );
    expect(retryInit.method).toBe("POST");
  });

  it("does not retry a 401 when the token is unchanged", async () => {
    const unauthorized = new Response("unauthorized", { status: 401 });
    const keycloakFetch = vi.fn().mockResolvedValue(unauthorized);
    const keycloak = {
      token: "console-token",
      fetch: keycloakFetch,
    } as unknown as Keycloak;

    const fetchImpl = createKeycloakFetch(keycloak);
    const response = await fetchImpl("http://example.test/admin", {
      headers: { Authorization: "Bearer console-token" },
    });

    expect(response.status).toBe(401);
    expect(keycloakFetch).toHaveBeenCalledTimes(1);
  });

  it("does not rewrite a non-Bearer Authorization header on 401 retry", async () => {
    const unauthorized = new Response("unauthorized", { status: 401 });
    const ok = new Response("{}");
    let token = "console-token";
    const keycloakFetch = vi.fn().mockImplementation(async () => {
      token = "refreshed-token";
      return keycloakFetch.mock.calls.length === 1 ? unauthorized : ok;
    });
    const keycloak = {
      get token() {
        return token;
      },
      fetch: keycloakFetch,
    } as unknown as Keycloak;

    const fetchImpl = createKeycloakFetch(keycloak);
    const response = await fetchImpl("http://example.test/admin", {
      headers: { Authorization: "DPoP other-token" },
    });

    expect(response.status).toBe(200);
    expect(keycloakFetch).toHaveBeenCalledTimes(2);
    const [, firstInit] = keycloakFetch.mock.calls[0];
    const [, retryInit] = keycloakFetch.mock.calls[1];
    expect(new Headers(firstInit.headers).get("Authorization")).toBe(
      "DPoP other-token",
    );
    expect(new Headers(retryInit.headers).get("Authorization")).toBe(
      "DPoP other-token",
    );
  });

  it("normalizes lowercase standard methods for DPoP proof matching", async () => {
    const response = new Response("{}");
    const keycloakFetch = vi.fn().mockResolvedValue(response);
    const keycloak = {
      token: "current-token",
      fetch: keycloakFetch,
    } as unknown as Keycloak;

    const fetchImpl = createKeycloakFetch(keycloak);
    await fetchImpl("http://example.test/admin", {
      method: "post",
      headers: { Authorization: "Bearer current-token" },
      body: "{}",
    });

    const [, init] = keycloakFetch.mock.calls[0];
    expect(init.method).toBe("POST");
  });

  it("preserves an inherited Request body when method is overridden to GET", async () => {
    const response = new Response("{}");
    const keycloakFetch = vi.fn().mockResolvedValue(response);
    const keycloak = {
      token: "current-token",
      fetch: keycloakFetch,
    } as unknown as Keycloak;

    const fetchImpl = createKeycloakFetch(keycloak);
    const request = new Request("http://example.test/admin/resources", {
      method: "POST",
      body: JSON.stringify({ name: "resource" }),
    });

    await fetchImpl(request, { method: "GET" });

    const [, init] = keycloakFetch.mock.calls[0];
    expect(init.method).toBe("GET");
    expect(init.body).toBeTruthy();
  });

  it("honors signal: null instead of inheriting an aborted Request signal", async () => {
    const response = new Response("{}");
    const keycloakFetch = vi.fn().mockResolvedValue(response);
    const keycloak = {
      token: "current-token",
      fetch: keycloakFetch,
    } as unknown as Keycloak;

    const controller = new AbortController();
    controller.abort();
    const fetchImpl = createKeycloakFetch(keycloak);
    const request = new Request("http://example.test/admin", {
      signal: controller.signal,
    });

    await fetchImpl(request, { signal: null });

    const [, init] = keycloakFetch.mock.calls[0];
    expect(init.signal).toBeNull();
  });

  it("inherits a Request signal when init.signal is undefined", async () => {
    const response = new Response("{}");
    const keycloakFetch = vi.fn().mockResolvedValue(response);
    const keycloak = {
      token: "current-token",
      fetch: keycloakFetch,
    } as unknown as Keycloak;

    const controller = new AbortController();
    const fetchImpl = createKeycloakFetch(keycloak);
    const request = new Request("http://example.test/admin", {
      signal: controller.signal,
    });

    await fetchImpl(request, { signal: undefined });

    const [, init] = keycloakFetch.mock.calls[0];
    expect(init.signal).toBe(request.signal);
  });

  it("inherits a Request body when init.body is null", async () => {
    const response = new Response("{}");
    const keycloakFetch = vi.fn().mockResolvedValue(response);
    const keycloak = {
      token: "current-token",
      fetch: keycloakFetch,
    } as unknown as Keycloak;

    const fetchImpl = createKeycloakFetch(keycloak);
    const request = new Request("http://example.test/admin/resources", {
      method: "POST",
      body: JSON.stringify({ name: "resource" }),
    });

    await fetchImpl(request, { body: null });

    const [, init] = keycloakFetch.mock.calls[0];
    expect(init.body).toBeTruthy();
  });

  it("aborts body buffering when the request signal is already aborted", async () => {
    const keycloakFetch = vi.fn();
    const keycloak = {
      token: "current-token",
      fetch: keycloakFetch,
    } as unknown as Keycloak;

    const controller = new AbortController();
    controller.abort();
    const fetchImpl = createKeycloakFetch(keycloak);
    const stream = new ReadableStream({
      start(streamController) {
        streamController.enqueue(new TextEncoder().encode("{}"));
        streamController.close();
      },
    });
    const request = new Request("http://example.test/admin", {
      method: "POST",
      body: stream,
      // @ts-expect-error duplex is required for streaming Request bodies in undici
      duplex: "half",
      signal: controller.signal,
    });

    await expect(fetchImpl(request)).rejects.toMatchObject({
      name: "AbortError",
    });
    expect(keycloakFetch).not.toHaveBeenCalled();
  });

  it("replays a POST Request body when retrying after 401", async () => {
    const payload = JSON.stringify({ name: "resource" });
    const unauthorized = new Response("unauthorized", { status: 401 });
    const ok = new Response("{}");
    const seenBodies: ArrayBuffer[] = [];
    let token = "stale-token";
    const keycloakFetch = vi.fn().mockImplementation(async (_url, init) => {
      // Mimic fetch consuming a one-shot body stream on every attempt.
      expect(init.body).toBeTruthy();
      seenBodies.push(await new Response(init.body).arrayBuffer());
      token = "refreshed-token";
      return keycloakFetch.mock.calls.length === 1 ? unauthorized : ok;
    });
    const keycloak = {
      get token() {
        return token;
      },
      fetch: keycloakFetch,
    } as unknown as Keycloak;

    const fetchImpl = createKeycloakFetch(keycloak);
    const request = new Request("http://example.test/admin/resources", {
      method: "POST",
      headers: {
        Authorization: "Bearer stale-token",
        "Content-Type": "application/json",
      },
      body: payload,
    });

    const response = await fetchImpl(request);

    expect(response.status).toBe(200);
    expect(keycloakFetch).toHaveBeenCalledTimes(2);
    expect(new TextDecoder().decode(seenBodies[0])).toBe(payload);
    expect(new TextDecoder().decode(seenBodies[1])).toBe(payload);
    const [, retryInit] = keycloakFetch.mock.calls[1];
    expect(new Headers(retryInit.headers).get("Authorization")).toBe(
      "Bearer refreshed-token",
    );
  });
});
