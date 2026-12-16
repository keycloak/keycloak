import KeycloakAdminClient, {
  asDpopAwareFetch,
} from "@keycloak/keycloak-admin-client";
import { beforeEach, describe, expect, it, vi } from "vitest";
import type { AdminClient } from "../../admin-client";
import { fetchAdminUI, postAdminUI } from "./admin-ui-endpoint";

describe("admin-ui-endpoint", () => {
  let adminClient: AdminClient;
  let fetchMock: ReturnType<typeof vi.fn>;

  beforeEach(() => {
    fetchMock = vi.fn().mockResolvedValue(new Response("{}"));
    adminClient = new KeycloakAdminClient({
      baseUrl: "http://localhost:8080",
      realmName: "test",
      requestOptions: { headers: { "X-Custom-Header": "custom" } },
      fetch: asDpopAwareFetch(fetchMock),
    });
    adminClient.registerTokenProvider({
      getAccessToken: () => Promise.resolve("token"),
    });
  });

  const sentHeaders = () => new Headers(fetchMock.mock.calls[0][1].headers);

  it("sends the headers configured on the admin client with fetchAdminUI", async () => {
    await fetchAdminUI(adminClient, "ui-ext/info");

    expect(sentHeaders().get("X-Custom-Header")).toBe("custom");
    expect(sentHeaders().get("Authorization")).toBe("Bearer token");
  });

  it("sends the headers configured on the admin client with postAdminUI", async () => {
    await postAdminUI(adminClient, "ui-ext/endpoint", {});

    expect(sentHeaders().get("X-Custom-Header")).toBe("custom");
    expect(sentHeaders().get("Authorization")).toBe("Bearer token");
    expect(sentHeaders().get("Content-Type")).toBe("application/json");
  });
});
