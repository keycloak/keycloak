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

  it("does not rewrite a non-Bearer Authorization header", async () => {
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
});
