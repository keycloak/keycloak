import { DecisionEffect } from "@keycloak/keycloak-admin-client/lib/defs/policyRepresentation";
import { render, screen } from "@testing-library/react";
import { expect, it, vi } from "vitest";
import { PermissionEvaluationResult } from "./PermissionEvaluationResult";

vi.mock("react-i18next", () => ({
  useTranslation: () => ({
    t: (key: string, values?: { name: string; status: string }) =>
      values ? `${values.name} ${values.status}` : key,
  }),
}));

it("groups member permissions by their recorded decision and other permissions by status", () => {
  render(
    <PermissionEvaluationResult
      evaluateResult={{
        results: [
          {
            policies: [
              {
                policy: { id: "1", name: "Other administrator" },
                status: DecisionEffect.Permit,
                memberScopeDecision: "NO_GRANT",
              },
              {
                policy: { id: "2", name: "Restricted members" },
                status: DecisionEffect.Deny,
                memberScopeDecision: "EXPLICIT_DENY",
              },
              {
                policy: { id: "3", name: "Users" },
                status: DecisionEffect.Permit,
              },
            ],
          },
        ],
      }}
    />,
  );

  const listText = (name: string) =>
    screen.getByRole("list", { name }).textContent;
  expect(listText("permissionsWithoutGrant")).toBe(
    "Other administrator memberScopeDecision.NO_GRANT",
  );
  expect(listText("deniedPermissions")).toBe(
    "Restricted members memberScopeDecision.EXPLICIT_DENY",
  );
  expect(listText("grantedPermissions")).toBe("Users PERMIT");
});
