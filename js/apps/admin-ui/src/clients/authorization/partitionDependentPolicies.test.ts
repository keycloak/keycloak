import { describe, expect, it } from "vitest";
import { partitionDependentPolicies } from "./partitionDependentPolicies";

describe("partitionDependentPolicies", () => {
  const deletedPolicyId = "policy-a";

  it("marks dependents with only the deleted policy as removed", () => {
    const { willBeDeleted, willRemain } = partitionDependentPolicies(
      deletedPolicyId,
      [
        {
          id: "first",
          name: "First",
          associatedPolicies: [{ id: deletedPolicyId }],
        },
      ],
    );

    expect(willBeDeleted.map((p) => p.name)).toEqual(["First"]);
    expect(willRemain).toEqual([]);
  });

  it("marks dependents that keep other policies as remaining", () => {
    const { willBeDeleted, willRemain } = partitionDependentPolicies(
      deletedPolicyId,
      [
        {
          id: "second",
          name: "Second",
          associatedPolicies: [{ id: deletedPolicyId }, { id: "policy-b" }],
        },
      ],
    );

    expect(willBeDeleted).toEqual([]);
    expect(willRemain.map((p) => p.name)).toEqual(["Second"]);
  });

  it("splits mixed dependents like the issue reproducer", () => {
    const { willBeDeleted, willRemain } = partitionDependentPolicies(
      deletedPolicyId,
      [
        {
          id: "first",
          name: "First",
          associatedPolicies: [{ id: deletedPolicyId }],
        },
        {
          id: "second",
          name: "Second",
          associatedPolicies: [{ id: deletedPolicyId }, { id: "policy-b" }],
        },
      ],
    );

    expect(willBeDeleted.map((p) => p.name)).toEqual(["First"]);
    expect(willRemain.map((p) => p.name)).toEqual(["Second"]);
  });

  it("treats missing associatedPolicies as deleted", () => {
    const { willBeDeleted, willRemain } = partitionDependentPolicies(
      deletedPolicyId,
      [{ id: "orphan", name: "Orphan" }],
    );

    expect(willBeDeleted.map((p) => p.name)).toEqual(["Orphan"]);
    expect(willRemain).toEqual([]);
  });

  it("cascades deletion through dependents that only reference removed policies", () => {
    const { willBeDeleted, willRemain } = partitionDependentPolicies(
      deletedPolicyId,
      [
        {
          id: "first",
          name: "First",
          associatedPolicies: [{ id: deletedPolicyId }],
        },
        {
          id: "second",
          name: "Second",
          associatedPolicies: [{ id: deletedPolicyId }, { id: "first" }],
        },
      ],
    );

    expect(willBeDeleted.map((p) => p.name)).toEqual(["First", "Second"]);
    expect(willRemain).toEqual([]);
  });

  it("keeps a transitive dependent when another association survives", () => {
    const { willBeDeleted, willRemain } = partitionDependentPolicies(
      deletedPolicyId,
      [
        {
          id: "first",
          name: "First",
          associatedPolicies: [{ id: deletedPolicyId }],
        },
        {
          id: "second",
          name: "Second",
          associatedPolicies: [
            { id: deletedPolicyId },
            { id: "first" },
            { id: "policy-b" },
          ],
        },
      ],
    );

    expect(willBeDeleted.map((p) => p.name)).toEqual(["First"]);
    expect(willRemain.map((p) => p.name)).toEqual(["Second"]);
  });
});
