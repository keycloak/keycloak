type WithAssociatedPolicies<T> = T & {
  id?: string;
  associatedPolicies?: { id?: string }[];
};

/**
 * Mirrors AuthorizationProvider.delete: removing a policy also removes
 * dependents that end up with no associated policies, recursively.
 */
export function partitionDependentPolicies<T>(
  deletedPolicyId: string,
  dependents: WithAssociatedPolicies<T>[],
): { willBeDeleted: T[]; willRemain: T[] } {
  const deletedIds = new Set<string>([deletedPolicyId]);
  let changed = true;

  while (changed) {
    changed = false;
    for (const dependent of dependents) {
      const id = dependent.id;
      if (!id || deletedIds.has(id)) {
        continue;
      }

      const remaining = (dependent.associatedPolicies ?? []).filter(
        (policy) => policy.id && !deletedIds.has(policy.id),
      );
      if (remaining.length === 0) {
        deletedIds.add(id);
        changed = true;
      }
    }
  }

  const willBeDeleted: T[] = [];
  const willRemain: T[] = [];

  for (const dependent of dependents) {
    if (dependent.id && deletedIds.has(dependent.id)) {
      willBeDeleted.push(dependent);
    } else {
      willRemain.push(dependent);
    }
  }

  return { willBeDeleted, willRemain };
}
