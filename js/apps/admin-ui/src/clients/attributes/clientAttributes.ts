import type ClientRepresentation from "@keycloak/keycloak-admin-client/lib/defs/clientRepresentation";
import type { KeyValueType } from "../../components/key-value-form/key-value-convert";

export const CUSTOM_ATTRIBUTE_PREFIX = "custom.";

type PartitionedClientAttributes<T = string> = {
  internal: Record<string, T>;
  custom: Record<string, T>;
};

export enum CustomAttributeError {
  EmptyKey = "emptyKey",
  InvalidPrefix = "invalidPrefix",
  EmptyValue = "emptyValue",
  DuplicateKey = "duplicateKey",
}

export type CustomAttributeViolation = {
  index: number;
  error: CustomAttributeError;
};

// Raw key (no trim): the prefix must be followed by at least one non-blank character.
function isCustomClientAttribute(key: string): boolean {
  return (
    key.startsWith(CUSTOM_ATTRIBUTE_PREFIX) &&
    key.slice(CUSTOM_ATTRIBUTE_PREFIX.length).trim() !== ""
  );
}

// Null-prototype objects keep a "__proto__" key as plain data.
function emptyAttributes<T>(): Record<string, T> {
  return Object.create(null) as Record<string, T>;
}

function partitionClientAttributes<T>(
  attributes: Record<string, T> | undefined,
): PartitionedClientAttributes<T> {
  const internal = emptyAttributes<T>();
  const custom = emptyAttributes<T>();
  for (const [key, value] of Object.entries(attributes ?? {})) {
    const target = isCustomClientAttribute(key) ? custom : internal;
    target[key] = value;
  }
  return { internal, custom };
}

function toCustomAttributeList(
  custom: Record<string, unknown>,
): KeyValueType[] {
  return Object.entries(custom).map(([key, value]) => ({
    key,
    value: typeof value === "string" ? value : String(value),
  }));
}

// A row whose key and value are both blank is a placeholder, not an attribute.
function isBlankRow(row: KeyValueType): boolean {
  return row.key.trim() === "" && row.value.trim() === "";
}

// One violation per row: EmptyKey, then InvalidPrefix, EmptyValue, DuplicateKey.
function violationOf(
  row: KeyValueType,
  comparisonKey: string,
  seenKeys: ReadonlySet<string>,
): CustomAttributeError | undefined {
  const key = row.key.trim();
  if (key === "") return CustomAttributeError.EmptyKey;
  if (!isCustomClientAttribute(key)) return CustomAttributeError.InvalidPrefix;
  if (row.value.trim() === "") return CustomAttributeError.EmptyValue;
  if (seenKeys.has(comparisonKey)) return CustomAttributeError.DuplicateKey;
  return undefined;
}

// A raw key that already exists in the original is compared as is, so existing
// "custom.a" and "custom.a " are not duplicates; new keys are compared trimmed.
export function validateCustomAttributes(
  list: KeyValueType[],
  originalAttributes: Record<string, unknown> | undefined,
): CustomAttributeViolation[] {
  const seenKeys = new Set<string>();
  const violations: CustomAttributeViolation[] = [];
  list.forEach((row, index) => {
    if (isBlankRow(row)) return;
    const comparisonKey =
      originalAttributes && Object.hasOwn(originalAttributes, row.key)
        ? row.key
        : row.key.trim();
    const error = violationOf(row, comparisonKey, seenKeys);
    if (error !== undefined) violations.push({ index, error });
    seenKeys.add(comparisonKey);
  });
  return violations;
}

// Absent keys are not deleted by the server, so removed custom keys are sent as "".
// A raw key already present in the original is kept as is, not silently renamed.
function buildSubmittedAttributes(
  original: Record<string, unknown> | undefined,
  submittedInternal: Record<string, unknown> | undefined,
  customList: KeyValueType[],
): Record<string, unknown> {
  const { internal: originalInternal, custom: originalCustom } =
    partitionClientAttributes(original);
  const { internal: editedInternal } =
    partitionClientAttributes(submittedInternal);
  const submitted = Object.assign(
    emptyAttributes<unknown>(),
    originalInternal,
    editedInternal,
  );
  const customKeys = new Set<string>();
  for (const row of customList) {
    const key = Object.hasOwn(originalCustom, row.key)
      ? row.key
      : row.key.trim();
    if (!isCustomClientAttribute(key)) continue;
    customKeys.add(key);
    submitted[key] = row.value;
  }
  for (const key of Object.keys(originalCustom)) {
    if (!customKeys.has(key)) submitted[key] = "";
  }
  return submitted;
}

// Only blank strings mean "deleted"; numbers, booleans and arrays are kept.
function withoutDeletedAttributes(
  attributes: Record<string, unknown>,
): Record<string, unknown> {
  const kept = emptyAttributes<unknown>();
  for (const [key, value] of Object.entries(attributes)) {
    if (typeof value !== "string" || value.trim() !== "") kept[key] = value;
  }
  return kept;
}

type ClientFormModel = {
  formClient: ClientRepresentation;
  customAttributes: KeyValueType[];
};

// Splits the client: internal attributes feed the form, custom ones the key/value list.
export function toClientFormModel(
  client: ClientRepresentation,
): ClientFormModel {
  const { internal, custom } = partitionClientAttributes<unknown>(
    client.attributes,
  );
  return {
    formClient: { ...client, attributes: { ...internal } },
    customAttributes: toCustomAttributeList(custom),
  };
}

export function toClientToSave(
  original: ClientRepresentation,
  submitted: ClientRepresentation,
  customAttributes: KeyValueType[],
): ClientRepresentation {
  return {
    ...original,
    ...submitted,
    attributes: {
      ...buildSubmittedAttributes(
        original.attributes,
        submitted.attributes,
        customAttributes,
      ),
    },
  };
}

// Drops the custom attributes the server deleted, so they do not come back as
// rows. Blank internal ones are kept: Revert resets a form field only if present.
export function toSavedClient(
  client: ClientRepresentation,
): ClientRepresentation {
  const { internal, custom } = partitionClientAttributes<unknown>(
    client.attributes,
  );
  return {
    ...client,
    attributes: { ...internal, ...withoutDeletedAttributes(custom) },
  };
}

type CustomAttributeFieldError = {
  name: `customAttributes.${number}.key` | `customAttributes.${number}.value`;
  messageKey: string;
};

export function toDisplayKey(storedKey: string): string {
  return storedKey.startsWith(CUSTOM_ATTRIBUTE_PREFIX)
    ? storedKey.slice(CUSTOM_ATTRIBUTE_PREFIX.length)
    : storedKey;
}

// No trim: validation reports a blank name instead of silently fixing it.
export function toStoredKey(displayKey: string): string {
  return displayKey === "" ? "" : `${CUSTOM_ATTRIBUTE_PREFIX}${displayKey}`;
}

// Keys of the rows to hide: neither the full key nor the value contains the query.
export function keysHiddenBySearch(
  list: KeyValueType[],
  query: string,
): string[] {
  const needle = query.trim().toLowerCase();
  if (needle === "") return [];
  const hidden = list.filter(
    ({ key, value }) =>
      key !== "" &&
      !key.toLowerCase().includes(needle) &&
      !value.toLowerCase().includes(needle),
  );
  return [...new Set(hidden.map(({ key }) => key))];
}

const FIELD_ERRORS: Record<
  CustomAttributeError,
  { field: "key" | "value"; messageKey: string }
> = {
  [CustomAttributeError.EmptyKey]: {
    field: "key",
    messageKey: "keyError",
  },
  [CustomAttributeError.InvalidPrefix]: {
    field: "key",
    messageKey: "customAttributeInvalidPrefixError",
  },
  [CustomAttributeError.DuplicateKey]: {
    field: "key",
    messageKey: "customAttributeDuplicateKeyError",
  },
  [CustomAttributeError.EmptyValue]: {
    field: "value",
    messageKey: "valueError",
  },
};

export function toCustomAttributeFieldErrors(
  violations: CustomAttributeViolation[],
): CustomAttributeFieldError[] {
  return violations.map(({ index, error }) => ({
    name: `customAttributes.${index}.${FIELD_ERRORS[error].field}`,
    messageKey: FIELD_ERRORS[error].messageKey,
  }));
}
