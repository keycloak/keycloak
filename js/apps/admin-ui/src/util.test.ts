import { describe, expect, it } from "vitest";
import {
  convertAttributeNameToForm,
  convertFormValuesToObject,
  convertToFormValues,
  pickChangedAttributes,
  resolveDisplayName,
} from "./util";

const TOKEN = "🍺";

describe("Tests the form convert util functions", () => {
  it("convert to form values", () => {
    const given = {
      name: "client",
      other: { one: "1", two: "2" },
      attributes: { one: ["1"] },
    };
    const values: { [index: string]: any } = {};
    const spy = (name: string, value: any) => (values[name] = value);

    //when
    convertToFormValues(given, spy);

    //then
    expect(values).toEqual({
      name: "client",
      other: { one: "1", two: "2" },
      attributes: [{ key: "one", value: "1" }],
    });
  });

  it("convert save values", () => {
    const given = {
      name: "client",
      attributes: [{ key: "one", value: "1" }],
      config: { [`one${TOKEN}two`]: "3" },
    };

    //when
    const values = convertFormValuesToObject(given);

    //then
    expect(values).toEqual({
      name: "client",
      attributes: { one: ["1"] },
      config: { "one.two": "3" },
    });
  });

  it("convert attributes flatten", () => {
    const given = {
      name: "test",
      description: "",
      type: "default",
      attributes: {
        [`display${TOKEN}on${TOKEN}consent${TOKEN}screen`]: "true",
        [`include${TOKEN}in${TOKEN}token${TOKEN}scope`]: "true",
        [`gui${TOKEN}order`]: "1",
        [`consent${TOKEN}screen${TOKEN}text`]: "",
      },
    };

    //when
    const values = convertFormValuesToObject(given);

    //then
    expect(values).toEqual({
      name: "test",
      description: "",
      type: "default",
      attributes: {
        "display.on.consent.screen": "true",
        "include.in.token.scope": "true",
        "gui.order": "1",
        "consent.screen.text": "",
      },
    });
  });

  it("convert flatten attributes to object", () => {
    const given = {
      attributes: {
        "display.on.consent.screen": "true",
        "include.in.token.scope": "true",
        "gui.order": "1",
        "consent.screen.text": "",
      },
    };
    const values: { [index: string]: any } = {};
    const spy = (name: string, value: any) => (values[name] = value);

    //when
    convertToFormValues(given, spy);

    //then
    expect(values).toEqual({
      [`attributes.display${TOKEN}on${TOKEN}consent${TOKEN}screen`]: "true",
      [`attributes.include${TOKEN}in${TOKEN}token${TOKEN}scope`]: "true",
      [`attributes.gui${TOKEN}order`]: "1",
      [`attributes.consent${TOKEN}screen${TOKEN}text`]: "",
    });
  });

  it("convert empty to empty object", () => {
    const given = { attributes: [{ key: "", value: "" }] };

    //when
    const values = convertFormValuesToObject(given);

    //then
    expect(values).toEqual({
      attributes: {},
    });
  });

  it("convert single element arrays to string", () => {
    const given = {
      config: {
        group: ["one"],
        "another.nested": ["value"],
      },
    };
    const values: { [index: string]: any } = {};
    const spy = (name: string, value: any) => (values[name] = value);

    //when
    convertToFormValues(given, spy);

    //then
    expect(values).toEqual({
      "config.group": "one",
      [`config.another${TOKEN}nested`]: "value",
    });
  });

  it("should convert attribute name to form", () => {
    const given = "attributes.some.strange.attribute";

    //when
    const form = convertAttributeNameToForm(given);

    //then
    expect(form).toEqual(`attributes.some${TOKEN}strange${TOKEN}attribute`);
  });
});

const mockT = ((key: string) => {
  const translations: Record<string, string> = {
    custom: "Custom Attribute",
    myRealmName: "My Translated Realm",
  };
  return translations[key] ?? key;
}) as any;

describe("resolveDisplayName", () => {
  it("returns plain display name without translating", () => {
    expect(resolveDisplayName(mockT, "My Realm", "fallback")).toBe("My Realm");
  });

  it("does not translate display name that matches a translation key", () => {
    expect(resolveDisplayName(mockT, "custom", "fallback")).toBe("custom");
  });

  it("translates display name when it is a bundle key", () => {
    expect(resolveDisplayName(mockT, "${myRealmName}", "fallback")).toBe(
      "My Translated Realm",
    );
  });

  it("returns fallback when display name is undefined", () => {
    expect(resolveDisplayName(mockT, undefined, "my-realm")).toBe("my-realm");
  });

  it("returns fallback when display name is empty", () => {
    expect(resolveDisplayName(mockT, "", "my-realm")).toBe("my-realm");
  });
});

describe("pickChangedAttributes", () => {
  it("compares the attributes with the baseline", () => {
    const attributes = { a: "1", b: "new", c: undefined, d: [] };
    const baseline = { a: "1", b: "2", c: "3", d: ["4"] };

    expect(
      pickChangedAttributes(attributes, baseline, { a: true }),
    ).toStrictEqual({ b: "new", c: undefined, d: [] });
  });

  it("ignores empty values that the fields added", () => {
    const attributes = { a: "", b: [], c: [{ acr: "gold", uri: "" }] };
    const baseline = { a: undefined, b: undefined, c: [{ acr: "gold" }] };

    expect(pickChangedAttributes(attributes, baseline)).toEqual({});
  });

  it("uses the dirty fields for attributes without a baseline", () => {
    const attributes = { a: "1", b: "2", c: "3" };

    expect(
      pickChangedAttributes(attributes, {}, { a: true, b: false }),
    ).toEqual({ a: "1" });
  });

  it("returns no attributes when there are none", () => {
    expect(pickChangedAttributes()).toEqual({});
  });
});
