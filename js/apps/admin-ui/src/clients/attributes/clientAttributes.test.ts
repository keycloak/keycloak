import type ClientRepresentation from "@keycloak/keycloak-admin-client/lib/defs/clientRepresentation";
import { describe, expect, it } from "vitest";
import type { KeyValueType } from "../../components/key-value-form/key-value-convert";
import {
  CUSTOM_ATTRIBUTE_PREFIX,
  CustomAttributeError,
  keysHiddenBySearch,
  toClientFormModel,
  toClientToSave,
  toCustomAttributeFieldErrors,
  toDisplayKey,
  toSavedClient,
  toStoredKey,
  validateCustomAttributes,
} from "./clientAttributes";

const withAttributes = (attributes: Record<string, unknown>) =>
  ({ clientId: "app", attributes }) as ClientRepresentation;

describe("toClientFormModel", () => {
  it("splits custom keys (string values) from internal ones (unchanged)", () => {
    const { customAttributes, formClient } = toClientFormModel(
      withAttributes({
        "custom.team": "blue",
        "custom.limit": 5,
        owner: "api",
        duration: 30,
      }),
    );

    expect(customAttributes).toEqual([
      { key: "custom.team", value: "blue" },
      { key: "custom.limit", value: "5" },
    ]);
    expect(formClient.attributes).toEqual({ owner: "api", duration: 30 });
  });

  it("keeps a bare custom. key (empty name) internal", () => {
    const { formClient, customAttributes } = toClientFormModel(
      withAttributes({ "custom.": "a", "custom.   ": "b" }),
    );

    expect(customAttributes).toEqual([]);
    expect(formClient.attributes).toEqual({
      "custom.": "a",
      "custom.   ": "b",
    });
  });

  it("keeps a __proto__ key as internal data without polluting", () => {
    const attributes = JSON.parse(
      '{"__proto__": {"polluted": "yes"}, "custom.owner": "me"}',
    ) as Record<string, unknown>;

    const { formClient, customAttributes } = toClientFormModel(
      withAttributes(attributes),
    );

    expect(
      Object.getOwnPropertyDescriptor(formClient.attributes, "__proto__")
        ?.value,
    ).toEqual({ polluted: "yes" });
    expect(customAttributes).toEqual([{ key: "custom.owner", value: "me" }]);
    expect(({} as Record<string, unknown>).polluted).toBeUndefined();
  });
});

describe("toClientToSave", () => {
  const save = (
    original: Record<string, unknown>,
    submitted: Record<string, unknown>,
    list: KeyValueType[],
  ) =>
    toClientToSave(withAttributes(original), withAttributes(submitted), list)
      .attributes;

  it("preserves the original internal keys the form omits", () => {
    expect(save({ owner: "api", duration: 30 }, {}, [])).toEqual({
      owner: "api",
      duration: 30,
    });
  });

  it("lets the submitted internal value win over the original", () => {
    expect(save({ owner: "old" }, { owner: "edited" }, [])).toEqual({
      owner: "edited",
    });
  });

  it("sends an empty string for a custom key removed from the list", () => {
    expect(
      save({ "custom.keep": "1", "custom.gone": "2" }, {}, [
        { key: "custom.keep", value: "1" },
      ]),
    ).toEqual({ "custom.keep": "1", "custom.gone": "" });
  });

  it("keeps an existing raw key with a trailing space", () => {
    const attributes = save({ "custom.a ": "v" }, {}, [
      { key: "custom.a ", value: "v" },
    ]);

    expect(attributes).toEqual({ "custom.a ": "v" });
    expect(Object.hasOwn(attributes ?? {}, "custom.a")).toBe(false);
  });

  it("trims a new key and ignores a row without the prefix", () => {
    expect(
      save({}, {}, [
        { key: " custom.x ", value: "1" },
        { key: "owner", value: "hijacked" },
      ]),
    ).toEqual({ "custom.x": "1" });
  });
});

describe("toSavedClient", () => {
  it("drops empty or blank custom attributes and keeps non-string values", () => {
    const saved = toSavedClient(
      withAttributes({
        "custom.kept": "x",
        "custom.empty": "",
        "custom.blank": "   ",
        "custom.zero": 0,
        "custom.no": false,
        "custom.nothing": null,
      }),
    );

    expect(saved.attributes).toEqual({
      "custom.kept": "x",
      "custom.zero": 0,
      "custom.no": false,
      "custom.nothing": null,
    });
  });

  it("keeps blank internal attributes so Revert resets their field", () => {
    const saved = toSavedClient(
      withAttributes({ "frontchannel.logout.url": "", owner: "  " }),
    );

    expect(saved.attributes).toEqual({
      "frontchannel.logout.url": "",
      owner: "  ",
    });
  });
});

describe("validateCustomAttributes", () => {
  const { EmptyKey, InvalidPrefix, EmptyValue, DuplicateKey } =
    CustomAttributeError;

  it.each([
    ["EmptyKey for a blank key with a value", " ", "v", EmptyKey],
    ["InvalidPrefix over EmptyValue", "owner", "", InvalidPrefix],
    ["EmptyValue over DuplicateKey", "custom.a", " ", EmptyValue],
  ])("reports one error per row: %s", (_label, key, value, error) => {
    const list = [
      { key: "custom.a", value: "1" },
      { key, value },
    ];

    expect(validateCustomAttributes(list, undefined)).toEqual([
      { index: 1, error },
    ]);
  });

  it("reports DuplicateKey when nothing else is wrong", () => {
    const list = [
      { key: "custom.a", value: "1" },
      { key: "custom.a", value: "2" },
    ];

    expect(validateCustomAttributes(list, undefined)).toEqual([
      { index: 1, error: DuplicateKey },
    ]);
  });

  it("counts an invalid row as seen for later duplicates", () => {
    const list = [
      { key: "custom.a", value: "" },
      { key: "custom.a", value: "x" },
    ];

    expect(validateCustomAttributes(list, {})).toEqual([
      { index: 0, error: EmptyValue },
      { index: 1, error: DuplicateKey },
    ]);
  });

  it("ignores a row that is entirely empty", () => {
    expect(
      validateCustomAttributes(
        [
          { key: "", value: "" },
          { key: "  ", value: " " },
        ],
        undefined,
      ),
    ).toEqual([]);
  });

  it("flags two new rows custom.b and 'custom.b ' as duplicates", () => {
    const list = [
      { key: "custom.b", value: "1" },
      { key: "custom.b ", value: "2" },
    ];

    expect(validateCustomAttributes(list, {})).toEqual([
      { index: 1, error: DuplicateKey },
    ]);
  });

  it("accepts original keys 'custom.a' and 'custom.a ' listed as is", () => {
    const original = { "custom.a": "1", "custom.a ": "2" };
    const list = [
      { key: "custom.a", value: "1" },
      { key: "custom.a ", value: "2" },
    ];

    expect(validateCustomAttributes(list, original)).toEqual([]);
  });

  it("flags a new 'custom.a ' row against an existing 'custom.a'", () => {
    const list = [
      { key: "custom.a", value: "1" },
      { key: "custom.a ", value: "2" },
    ];

    expect(validateCustomAttributes(list, { "custom.a": "1" })).toEqual([
      { index: 1, error: DuplicateKey },
    ]);
  });
});

describe("toCustomAttributeFieldErrors", () => {
  it.each([
    [CustomAttributeError.EmptyKey, "key", "keyError"],
    [
      CustomAttributeError.InvalidPrefix,
      "key",
      "customAttributeInvalidPrefixError",
    ],
    [
      CustomAttributeError.DuplicateKey,
      "key",
      "customAttributeDuplicateKeyError",
    ],
    [CustomAttributeError.EmptyValue, "value", "valueError"],
  ])("maps error %s to the %s field", (error, field, messageKey) => {
    expect(toCustomAttributeFieldErrors([{ index: 3, error }])).toEqual([
      { name: `customAttributes.3.${field}`, messageKey },
    ]);
  });
});

describe("display keys and search", () => {
  it("round-trips a name through the stored key", () => {
    for (const name of ["owner", "a.b", "custom.x"]) {
      expect(toDisplayKey(toStoredKey(name))).toBe(name);
    }
    expect(toStoredKey("owner")).toBe(`${CUSTOM_ATTRIBUTE_PREFIX}owner`);
  });

  it("keeps an empty key empty and a non-prefixed key as is", () => {
    expect(toStoredKey("")).toBe("");
    expect(toDisplayKey("")).toBe("");
    expect(toDisplayKey("owner")).toBe("owner");
  });

  const list = [
    { key: "custom.owner", value: "Alpha" },
    { key: "custom.team", value: "ops" },
    { key: "", value: "zzz" },
  ];

  it("hides nothing for an empty query", () => {
    expect(keysHiddenBySearch(list, "")).toEqual([]);
  });

  it("filters by name", () => {
    expect(keysHiddenBySearch(list, "own")).toEqual(["custom.team"]);
  });

  it("filters by value, ignoring case", () => {
    expect(keysHiddenBySearch(list, "ALPHA")).toEqual(["custom.team"]);
  });

  it("never returns an empty key", () => {
    expect(keysHiddenBySearch(list, "nomatch")).not.toContain("");
  });
});
