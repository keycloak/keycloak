export function mergeBrowserSecurityHeaderEdits(
  stored: Readonly<Record<string, string>> | undefined,
  values: Readonly<Record<string, string>>,
  dirty: Readonly<Partial<Record<string, boolean>>> | undefined,
): Readonly<Record<string, string>> | undefined {
  const changes = Object.entries(values).filter(
    ([key]) => dirty?.[key] === true,
  );
  return changes.length === 0
    ? stored
    : { ...stored, ...Object.fromEntries(changes) };
}
