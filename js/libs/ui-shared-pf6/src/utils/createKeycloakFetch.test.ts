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

  it("retries once on 401 with a fresh Bearer token", async () => {
    const unauthorized = new Response("unauthorized", { status: 401 });
    const ok = new Response("{}");
    const keycloakFetch = vi
      .fn()
      .mockResolvedValueOnce(unauthorized)
      .mockResolvedValueOnce(ok);
    const keycloak = {
      token: "refreshed-token",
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

  it("replays a POST Request body when retrying after 401", async () => {
    const payload = JSON.stringify({ name: "resource" });
    const unauthorized = new Response("unauthorized", { status: 401 });
    const ok = new Response("{}");
    const seenBodies: ArrayBuffer[] = [];
    const keycloakFetch = vi.fn().mockImplementation(async (_url, init) => {
      // Mimic fetch consuming a one-shot body stream on every attempt.
      expect(init.body).toBeTruthy();
      seenBodies.push(await new Response(init.body).arrayBuffer());
      return keycloakFetch.mock.calls.length === 1 ? unauthorized : ok;
    });
    const keycloak = {
      token: "refreshed-token",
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
