type WithAssociatedPolicies<T> = T & {
  associatedPolicies?: { id?: string }[];
};

/**
 * Mirrors AuthorizationProvider.delete: a dependent is removed only when
 * removing the deleted policy leaves it with no associated policies.
 */
export function partitionDependentPolicies<T>(
  deletedPolicyId: string,
  dependents: WithAssociatedPolicies<T>[],
): { willBeDeleted: T[]; willRemain: T[] } {
  const willBeDeleted: T[] = [];
  const willRemain: T[] = [];

  for (const dependent of dependents) {
    const remaining = (dependent.associatedPolicies ?? []).filter(
      (policy) => policy.id !== deletedPolicyId,
    );
    if (remaining.length === 0) {
      willBeDeleted.push(dependent);
    } else {
      willRemain.push(dependent);
    }
  }

  return { willBeDeleted, willRemain };
}
