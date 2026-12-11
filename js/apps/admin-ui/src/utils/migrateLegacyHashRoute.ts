import { joinPath } from "./joinPath";

/**
 * Migrates a legacy hash route (`#/...`) to a browser-router pathname.
 * Keeps path encoding intact so parameters such as `%2522-…` or `team%2F…`
 * are not corrupted, and preserves the outer query string (e.g. OIDC `code`
 * / `state`) while merging any query already present in the hash.
 */
export function migrateLegacyHashRoute(
  hash: string,
  search: string,
  basename: string,
): string | null {
  if (!hash.startsWith("#/")) {
    return null;
  }

  const hashRoute = hash.slice(1);
  const queryIndex = hashRoute.indexOf("?");
  const hashPath =
    queryIndex === -1 ? hashRoute : hashRoute.slice(0, queryIndex);
  const hashQuery = queryIndex === -1 ? "" : hashRoute.slice(queryIndex + 1);

  const params = new URLSearchParams(
    search.startsWith("?") ? search.slice(1) : search,
  );
  if (hashQuery) {
    new URLSearchParams(hashQuery).forEach((value, key) => {
      params.set(key, value);
    });
  }

  const path = joinPath(basename, hashPath);
  const query = params.toString();
  return query ? `${path}?${query}` : path;
}
