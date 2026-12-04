import { TFunction } from "i18next";
import { describe, expect, it } from "vitest";
import { translationKeyHelperText } from "./translationKeyHelperText";

const messages: Record<string, string> = {
  "role_offline-access": "Offline access",
  translationKeyHelperText: "Displayed as {{value}}",
};

const t = ((key: string, options?: { value?: string }) =>
  (messages[key] ?? key).replace(
    "{{value}}",
    options?.value ?? "",
  )) as TFunction;

describe("translationKeyHelperText", () => {
  it("names the text a translation key resolves to", () => {
    expect(translationKeyHelperText(t, "${role_offline-access}")).toBe(
      "Displayed as Offline access",
    );
  });

  it("falls back to the key when the bundle has no message", () => {
    expect(translationKeyHelperText(t, "${client_custom}")).toBe(
      "Displayed as client_custom",
    );
  });

  it("returns nothing for a plain value", () => {
    expect(translationKeyHelperText(t, "Offline access")).toBeUndefined();
  });

  it("returns nothing when the key is only part of the value", () => {
    expect(
      translationKeyHelperText(t, "Role ${role_offline-access}"),
    ).toBeUndefined();
  });

  it("returns nothing for an empty or missing value", () => {
    expect(translationKeyHelperText(t, "")).toBeUndefined();
    expect(translationKeyHelperText(t, undefined)).toBeUndefined();
  });
});
