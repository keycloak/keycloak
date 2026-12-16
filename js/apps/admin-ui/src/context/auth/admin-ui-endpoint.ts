import type { AdminClient } from "../../admin-client";
import { fetchWithError } from "../../utils/fetchWithError";
import { getAuthorizationHeaders } from "../../utils/getAuthorizationHeaders";
import { joinPath } from "../../utils/joinPath";
import { UiRealmInfo } from "./uiRealmInfo";

function buildHeaders(
  adminClient: AdminClient,
  accessToken: string | undefined,
  extraHeaders: Record<string, string> = {},
): Headers {
  return new Headers([
    ...new Headers(adminClient.getRequestOptions()?.headers).entries(),
    ...Object.entries(getAuthorizationHeaders(accessToken)),
    ...Object.entries(extraHeaders),
  ]);
}

export async function fetchAdminUI<T>(
  adminClient: AdminClient,
  endpoint: string,
  query?: Record<string, string>,
): Promise<T> {
  const accessToken = await adminClient.getAccessToken();
  const baseUrl = adminClient.baseUrl;

  const response = await fetchWithError(
    joinPath(
      baseUrl,
      "admin/realms",
      encodeURIComponent(adminClient.realmName),
      endpoint,
    ) + (query ? "?" + new URLSearchParams(query) : ""),
    {
      method: "GET",
      headers: buildHeaders(adminClient, accessToken),
    },
    adminClient.getFetch(),
  );

  return await response.json();
}

export async function postAdminUI<T>(
  adminClient: AdminClient,
  endpoint: string,
  body: unknown,
): Promise<T | undefined> {
  const accessToken = await adminClient.getAccessToken();
  const baseUrl = adminClient.baseUrl;

  const response = await fetchWithError(
    joinPath(
      baseUrl,
      "admin/realms",
      encodeURIComponent(adminClient.realmName),
      endpoint,
    ),
    {
      method: "POST",
      headers: buildHeaders(adminClient, accessToken, {
        "Content-Type": "application/json",
      }),
      body: JSON.stringify(body),
    },
    adminClient.getFetch(),
  );

  const text = await response.text();
  return text ? JSON.parse(text) : undefined;
}

export async function fetchRealmInfo(
  adminClient: AdminClient,
): Promise<UiRealmInfo> {
  return fetchAdminUI(adminClient, `ui-ext/info`);
}
