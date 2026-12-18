import { expect, test } from "vitest";
import { mergeBrowserSecurityHeaderEdits } from "./browserSecurityHeaderEdits";

test("keeps an absent configuration absent despite rendered blank inputs", () => {
  expect(
    mergeBrowserSecurityHeaderEdits(
      undefined,
      { contentSecurityPolicy: "" },
      undefined,
    ),
  ).toBeUndefined();
});

test("adds one edit without disabling an untouched inherited header", () => {
  expect(
    mergeBrowserSecurityHeaderEdits(
      undefined,
      { contentSecurityPolicy: "", xFrameOptions: "DENY" },
      { xFrameOptions: true },
    ),
  ).toEqual({ xFrameOptions: "DENY" });
});

test("preserves customized and explicitly disabled headers", () => {
  const stored = Object.freeze({
    contentSecurityPolicy: "default-src 'self'",
    referrerPolicy: "",
    exampleHeader: "custom",
  });
  expect(
    mergeBrowserSecurityHeaderEdits(
      stored,
      { contentSecurityPolicy: "", referrerPolicy: "", xFrameOptions: "DENY" },
      { contentSecurityPolicy: false, xFrameOptions: true },
    ),
  ).toEqual({ ...stored, xFrameOptions: "DENY" });
});

test("keeps intentional clearing of a populated header", () => {
  const stored = {
    xFrameOptions: "SAMEORIGIN",
    referrerPolicy: "no-referrer",
  };
  expect(
    mergeBrowserSecurityHeaderEdits(
      stored,
      { xFrameOptions: "" },
      { xFrameOptions: true },
    ),
  ).toEqual({ xFrameOptions: "", referrerPolicy: "no-referrer" });
});

test("does not conflate an initialized empty map with an absent map", () => {
  const stored = {};
  expect(
    mergeBrowserSecurityHeaderEdits(
      stored,
      { referrerPolicy: "" },
      { referrerPolicy: false },
    ),
  ).toBe(stored);
});
