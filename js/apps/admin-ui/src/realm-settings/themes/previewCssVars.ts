/** Background used by the admin preview PageSection (not a PF token override). */
export function getAdminPreviewBackgroundColor(
  cssVars: Record<string, string>,
): string | undefined {
  return cssVars["--pf-t--global--background--color--primary--default"];
}
