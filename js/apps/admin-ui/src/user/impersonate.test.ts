import type KeycloakAdminClient from "@keycloak/keycloak-admin-client";
import { TFunction } from "i18next";
import { describe, expect, it, vi } from "vitest";
import { impersonate, s256CodeChallenge } from "./impersonate";

it("derives the S256 code challenge of RFC 7636, appendix B", async () => {
  expect(
    await s256CodeChallenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"),
  ).toBe("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM");
});

describe("impersonation handoff", () => {
  const realmOrigin = "https://realm.example";
  const landingUrl = `${realmOrigin}/realms/r/login-actions/impersonate`;
  const redirect = `${realmOrigin}/realms/r/account`;

  async function start() {
    const tab = { location: { href: "" }, postMessage: vi.fn() };
    const impersonation = vi.fn().mockResolvedValue({
      code: "the-code",
      landingUrl,
      sameRealm: true,
      redirect,
    });
    const result = impersonate(
      { users: { impersonation } } as unknown as KeycloakAdminClient,
      "user-id",
      tab as unknown as Window,
      ((key: string) => key) as unknown as TFunction,
    );
    await vi.waitFor(() => expect(tab.location.href).toBe(landingUrl));
    return { tab, impersonation, result };
  }

  const send = (source: unknown, origin: string, data: string) =>
    window.dispatchEvent(
      new MessageEvent("message", { source: source as Window, origin, data }),
    );

  it("hands the code only to the landing page in the opened tab, and ends once the realm's host started the session", async () => {
    const { tab, impersonation, result } = await start();

    send(window, realmOrigin, "kc-impersonation-ready");
    send(tab, "https://other.example", "kc-impersonation-ready");
    expect(tab.postMessage).not.toHaveBeenCalled();

    send(tab, realmOrigin, "kc-impersonation-ready");
    expect(tab.postMessage).toHaveBeenCalledOnce();
    const [message, targetOrigin] = tab.postMessage.mock.calls[0];
    expect(targetOrigin).toBe(realmOrigin);
    expect(message).toMatchObject({
      type: "kc-impersonation",
      code: "the-code",
    });
    expect(impersonation.mock.calls[0][0].codeChallenge).toBe(
      await s256CodeChallenge(message.verifier),
    );

    send(tab, realmOrigin, "kc-impersonation-done");
    await expect(result).resolves.toEqual({ sameRealm: true, redirect });
  });

  it("fails when the realm's host refuses the code", async () => {
    const { tab, result } = await start();

    send(tab, realmOrigin, "kc-impersonation-ready");
    send(tab, realmOrigin, "kc-impersonation-failed");

    await expect(result).rejects.toThrow("impersonateRefused");
  });
});
