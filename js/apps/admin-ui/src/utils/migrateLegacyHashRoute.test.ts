import { describe, expect, it } from "vitest";
import { migrateLegacyHashRoute } from "./migrateLegacyHashRoute";

describe("migrateLegacyHashRoute", () => {
  it("returns null when the URL is not a legacy hash route", () => {
    expect(migrateLegacyHashRoute("", "", "/admin/master/console")).toBeNull();
    expect(
      migrateLegacyHashRoute("#section", "", "/admin/master/console"),
    ).toBeNull();
  });

  it("keeps encoded path segments when moving the hash into the pathname", () => {
    expect(
      migrateLegacyHashRoute(
        "#/%2522-test/clients",
        "",
        "/admin/master/console",
      ),
    ).toBe("/admin/master/console/%2522-test/clients");

    expect(
      migrateLegacyHashRoute(
        "#/master/client-policies/team%2Fprofile",
        "",
        "/admin/master/console",
      ),
    ).toBe("/admin/master/console/master/client-policies/team%2Fprofile");
  });

  it("preserves the outer query string used by authorization callbacks", () => {
    expect(
      migrateLegacyHashRoute(
        "#/master/clients",
        "?code=abc&state=xyz",
        "/admin/master/console",
      ),
    ).toBe("/admin/master/console/master/clients?code=abc&state=xyz");
  });

  it("merges hash query parameters with the outer query string", () => {
    expect(
      migrateLegacyHashRoute(
        "#/master/clients?tab=settings",
        "?code=abc",
        "/admin/master/console",
      ),
    ).toBe("/admin/master/console/master/clients?code=abc&tab=settings");
  });
});
