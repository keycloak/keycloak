const VALID_POLICY_TYPES = new Set([
  "aggregate",
  "client",
  "user",
  "client-scope",
  "group",
  "regex",
  "role",
  "time",
  "js",
]);

/** Kept separate from PolicyDetails to avoid a circular import via Aggregate. */
export const isValidComponentType = (value: string) =>
  VALID_POLICY_TYPES.has(value);
