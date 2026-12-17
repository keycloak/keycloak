const ERROR_FIELDS = ["error", "errorMessage"];
// RFC 9457 problem details, returned by Admin API v2 as application/problem+json
const PROBLEM_FIELDS = ["detail", "title"];

export type FetchLike = typeof globalThis.fetch;

declare const dpopAwareFetchBrand: unique symbol;

/**
 * Fetch implementation known to attach DPoP proofs (e.g. from {@link asDpopAwareFetch}
 * / `createKeycloakFetch`). Distinct from plain {@link FetchLike} so console call sites
 * cannot pass global `fetch` by mistake.
 */
export type DpopAwareFetch = FetchLike & {
  readonly [dpopAwareFetchBrand]: true;
};

export function asDpopAwareFetch(fetchImpl: FetchLike): DpopAwareFetch {
  return fetchImpl as DpopAwareFetch;
}

export type NetworkErrorOptions = { response: Response; responseData: unknown };

export class NetworkError extends Error {
  response: Response;
  responseData: unknown;

  constructor(message: string, options: NetworkErrorOptions) {
    super(message);
    this.response = options.response;
    this.responseData = options.responseData;
  }
}

export async function fetchWithError(
  input: Request | string | URL,
  init?: RequestInit,
  fetchImpl: FetchLike = fetch,
) {
  const response = await fetchImpl(input, init);

  if (!response.ok) {
    const responseData = await parseResponse(response);
    const message = getErrorMessage(responseData);
    throw new NetworkError(message, {
      response,
      responseData,
    });
  }

  return response;
}

export async function parseResponse(response: Response): Promise<any> {
  if (!response.body) {
    return "";
  }

  const data = await response.text();

  try {
    return JSON.parse(data);
  } catch {
    return data;
  }
}

export function getErrorMessage(data: unknown): string {
  if (typeof data !== "object" || data === null) {
    return "Unable to determine error message.";
  }

  const record = data as Record<string, unknown>;

  for (const key of ERROR_FIELDS) {
    const value = record[key];

    if (typeof value === "string") {
      return value;
    }
  }

  for (const key of PROBLEM_FIELDS) {
    const value = record[key];

    if (typeof value === "string") {
      return appendViolations(value, record.violations);
    }
  }

  return "Network response was not OK.";
}

function appendViolations(message: string, violations: unknown): string {
  if (!Array.isArray(violations)) {
    return message;
  }

  const lines = violations
    .filter(
      (violation): violation is Record<string, unknown> =>
        typeof violation === "object" && violation !== null,
    )
    .map(({ field, message }) =>
      typeof field === "string" ? `${field}: ${message}` : `${message}`,
    );

  return lines.length > 0 ? `${message}\n${lines.join("\n")}` : message;
}
