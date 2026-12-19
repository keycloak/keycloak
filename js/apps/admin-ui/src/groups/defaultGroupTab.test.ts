import { describe, expect, it } from "vitest";
import {
  CHILD_GROUPS_TAB,
  MEMBERS_TAB,
  getDefaultGroupTab,
} from "./defaultGroupTab";

describe("getDefaultGroupTab", () => {
  it("opens Members when the group has members but no child groups", () => {
    expect(getDefaultGroupTab(0, 1)).toBe(MEMBERS_TAB);
    expect(getDefaultGroupTab(0, 5)).toBe(MEMBERS_TAB);
  });

  it("opens Child groups when the group has child groups", () => {
    expect(getDefaultGroupTab(2, 0)).toBe(CHILD_GROUPS_TAB);
    expect(getDefaultGroupTab(2, 3)).toBe(CHILD_GROUPS_TAB);
  });

  it("opens Child groups when the group is empty", () => {
    expect(getDefaultGroupTab(0, 0)).toBe(CHILD_GROUPS_TAB);
  });
});
