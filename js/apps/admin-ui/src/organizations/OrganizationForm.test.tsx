import { describe, expect, it } from "vitest";
import {
  convertToOrg,
  isAcceptedAlias,
  isValidAlias,
  OrganizationFormType,
  toAlias,
} from "./OrganizationForm";

describe("convertToOrg", () => {
  it("omits blank domain entries", () => {
    const form = {
      name: "test-org",
      alias: "test-org",
      domains: [""],
    } as OrganizationFormType;

    const result = convertToOrg(form);

    expect(result.domains).toEqual([]);
  });

  it("keeps valid domains and drops blanks mixed in", () => {
    const form = {
      name: "test-org",
      alias: "test-org",
      domains: ["example.com", "", "acme.com"],
    } as OrganizationFormType;

    const result = convertToOrg(form);

    expect(result.domains).toEqual([
      { name: "example.com", verified: false },
      { name: "acme.com", verified: false },
    ]);
  });

  it("trims whitespace from domain names", () => {
    const form = {
      name: "test-org",
      alias: "test-org",
      domains: [" example.com ", "  ", "acme.com"],
    } as OrganizationFormType;

    const result = convertToOrg(form);

    expect(result.domains).toEqual([
      { name: "example.com", verified: false },
      { name: "acme.com", verified: false },
    ]);
  });

  it("handles undefined domains with no serverDomains", () => {
    const form = {
      name: "test-org",
      alias: "test-org",
    } as OrganizationFormType;

    const result = convertToOrg(form);

    expect(result.domains).toBeUndefined();
  });

  it("passes through serverDomains when domains is undefined", () => {
    const form = {
      name: "test-org",
      alias: "test-org",
      serverDomains: [
        { name: "example.com", verified: true },
        { name: "acme.com", verified: false },
      ],
    } as OrganizationFormType;

    const result = convertToOrg(form);

    expect(result.domains).toEqual([
      { name: "example.com", verified: true },
      { name: "acme.com", verified: false },
    ]);
  });

  it("does not include serverDomains in the converted org", () => {
    const form = {
      name: "test-org",
      alias: "test-org",
      serverDomains: [{ name: "example.com", verified: true }],
    } as OrganizationFormType;

    const result = convertToOrg(form);

    expect(result).not.toHaveProperty("serverDomains");
  });
});

describe("toAlias", () => {
  it("replaces spaces in the name with hyphens", () => {
    expect(toAlias("Acme Corp")).toBe("Acme-Corp");
  });

  it("collapses runs of whitespace and trims the ends", () => {
    expect(toAlias("  Acme \t  Corp  ")).toBe("Acme-Corp");
  });

  it("drops control characters and backslashes", () => {
    expect(toAlias("Acme\u0007\\Corp")).toBe("AcmeCorp");
  });

  it("keeps characters the server accepts", () => {
    expect(toAlias("acme*corp/eu:1")).toBe("acme*corp/eu:1");
  });

  it("always produces an alias the server accepts", () => {
    for (const name of ["Acme Corp", " a\\b c ", "x\ny", "Ünïcode Ltd"]) {
      expect(isValidAlias(toAlias(name))).toBe(true);
    }
  });
});

describe("isValidAlias", () => {
  it("accepts an alias without forbidden characters", () => {
    expect(isValidAlias("acme-corp")).toBe(true);
  });

  it("rejects spaces, control characters and backslashes", () => {
    expect(isValidAlias("acme corp")).toBe(false);
    expect(isValidAlias("acme\tcorp")).toBe(false);
    expect(isValidAlias("acme\\corp")).toBe(false);
  });

  it("rejects the reserved alias but allows an asterisk inside an alias", () => {
    expect(isValidAlias("*")).toBe(false);
    expect(isValidAlias("acme*corp")).toBe(true);
  });
});

describe("isAcceptedAlias", () => {
  it("checks the name when the alias is empty", () => {
    expect(isAcceptedAlias("", "Acme Corp")).toBe(false);
    expect(isAcceptedAlias("", "acme")).toBe(true);
    expect(isAcceptedAlias(undefined, "a\\b")).toBe(false);
  });

  it("rejects names whose generated alias is empty or reserved", () => {
    expect(isAcceptedAlias(toAlias("\\"), "\\")).toBe(false);
    expect(isAcceptedAlias(toAlias("*"), "*")).toBe(false);
  });

  it("checks the alias itself when it is set", () => {
    expect(isAcceptedAlias("acme-corp", "Acme Corp")).toBe(true);
    expect(isAcceptedAlias("*", "acme")).toBe(false);
  });
});
