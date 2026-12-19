export const CHILD_GROUPS_TAB = 0;
export const MEMBERS_TAB = 1;

/**
 * A group that has members but no child groups opens on the Members tab,
 * every other group opens on the Child groups tab.
 */
export const getDefaultGroupTab = (
  subGroupCount: number,
  memberCount: number,
) => (subGroupCount === 0 && memberCount > 0 ? MEMBERS_TAB : CHILD_GROUPS_TAB);
