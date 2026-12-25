import type KeycloakAdminClient from "@keycloak/keycloak-admin-client";
import { TFunction } from "i18next";

const HANDOFF_TIMEOUT = 30_000;

/**
 * Hands a one-time code and its PKCE verifier to the landing page in `tab`, so the realm's own host sets the session
 * cookies even when the admin console runs on another host. Resolves once the session has started.
 */
export async function impersonate(
  adminClient: KeycloakAdminClient,
  id: string,
  tab: Window,
  t: TFunction,
) {
  const verifier = createCodeVerifier();
  const { code, landingUrl, sameRealm, redirect } =
    await adminClient.users.impersonation(
      { id, codeChallenge: await s256CodeChallenge(verifier) },
      { user: id, realm: adminClient.realmName },
    );
  const origin = new URL(landingUrl).origin;

  await new Promise<void>((resolve, reject) => {
    const timeout = setTimeout(
      () => finish(new Error(t("impersonateTimeout"))),
      HANDOFF_TIMEOUT,
    );

    function finish(error?: Error) {
      clearTimeout(timeout);
      window.removeEventListener("message", onMessage);
      if (error) {
        reject(error);
      } else {
        resolve();
      }
    }

    function onMessage(event: MessageEvent) {
      if (event.source !== tab || event.origin !== origin) {
        return;
      }
      if (event.data === "kc-impersonation-ready") {
        tab.postMessage({ type: "kc-impersonation", code, verifier }, origin);
      } else if (event.data === "kc-impersonation-done") {
        finish();
      } else if (event.data === "kc-impersonation-failed") {
        finish(new Error(t("impersonateRefused")));
      }
    }

    window.addEventListener("message", onMessage);
    tab.location.href = landingUrl;
  });

  return { sameRealm, redirect };
}

const createCodeVerifier = () =>
  base64Url(crypto.getRandomValues(new Uint8Array(32)));

export const s256CodeChallenge = async (verifier: string) =>
  base64Url(
    new Uint8Array(
      await crypto.subtle.digest("SHA-256", new TextEncoder().encode(verifier)),
    ),
  );

const base64Url = (bytes: Uint8Array) =>
  btoa(String.fromCharCode(...bytes))
    .replace(/\+/g, "-")
    .replace(/\//g, "_")
    .replace(/=+$/, "");
