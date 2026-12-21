import { expect, type Locator, type Page, test } from "@playwright/test";
import { v4 as uuid } from "uuid";
import adminClient from "../utils/AdminClient.ts";
import { login } from "../utils/login.ts";
import { goToRealm, goToRealmSettings } from "../utils/sidebar.ts";

const tabList = '[role="tablist"][aria-label="realm-settings-tabs"]';

// The sidebar collapses with a transition after the viewport narrows, and
// PatternFly shows scroll buttons after debouncing overflow detection. Wait
// for both before checking that the layout is stable.
async function waitForLayout(page: Page) {
  await page.locator(tabList).evaluate(
    (list) =>
      new Promise<void>((resolve, reject) => {
        let previous = "";
        let stableFrames = 0;
        const tabs = list.closest(".pf-v6-c-tabs");
        const deadline = performance.now() + 10_000;
        const check = () => {
          const scrollable = tabs?.classList.contains("pf-m-scrollable");
          if (list.scrollWidth > list.clientWidth + 1 && !scrollable) {
            if (performance.now() >= deadline) {
              reject(
                new Error(
                  "Scroll buttons did not appear for the overflowing realm settings tabs",
                ),
              );
              return;
            }
            requestAnimationFrame(check);
            return;
          }
          const { x, y, width, height } = list.getBoundingClientRect();
          const current = [
            x,
            y,
            width,
            height,
            document.documentElement.scrollWidth <= window.innerWidth,
          ].join();
          stableFrames = current === previous ? stableFrames + 1 : 0;
          previous = current;
          if (stableFrames >= 10) {
            resolve();
          } else if (performance.now() >= deadline) {
            reject(new Error("Realm settings tab layout did not settle"));
          } else {
            requestAnimationFrame(check);
          }
        };
        requestAnimationFrame(check);
      }),
  );
}

async function waitForScrollToFinish(list: Locator) {
  return list.evaluate(
    (element) =>
      new Promise<number>((resolve) => {
        let previous = element.scrollLeft;
        let stableFrames = 0;
        const check = () => {
          const current = element.scrollLeft;
          if (current === previous) {
            stableFrames += 1;
          } else {
            stableFrames = 0;
            previous = current;
          }
          if (stableFrames >= 10) {
            resolve(current);
          } else {
            requestAnimationFrame(check);
          }
        };
        requestAnimationFrame(check);
      }),
  );
}

async function expectTabVisibleAfterScroll(page: Page, tab: Locator) {
  await expect(tab).toBeInViewport({ ratio: 1 });
  await waitForScrollToFinish(page.locator(tabList));
  await expect(tab).toBeInViewport({ ratio: 1 });
}

async function scrollToTab(
  page: Page,
  direction: "forward" | "back",
  tab: Locator,
) {
  const arrow = page.getByRole("button", {
    name: `Scroll ${direction}`,
    disabled: false,
  });
  await expect(async () => {
    if (await arrow.isVisible()) {
      await arrow.click({ timeout: 500 });
    }
    await waitForScrollToFinish(page.locator(tabList));
    await expect(tab).toBeInViewport({ ratio: 1, timeout: 300 });
  }).toPass({ intervals: [100], timeout: 20_000 });
}

test.describe("Realm settings tab scrolling", () => {
  // Firefox can take over 20 seconds to sign in on its first test, and the
  // 320px round trip waits for more than 20 animated scrolls to settle.
  test.describe.configure({ timeout: 90_000 });
  const realmName = `realm-settings-tabs-${uuid()}`;

  test.beforeAll(() => adminClient.createRealm(realmName));
  test.afterAll(() => adminClient.deleteRealm(realmName));

  test.beforeEach(async ({ page }) => {
    await login(page);
    await goToRealm(page, realmName);
    await goToRealmSettings(page);
    await expect(page.getByTestId("rs-general-tab")).toBeVisible();
  });

  for (const width of [320, 640]) {
    test(`Scroll back to General at ${width}px`, async ({ page }) => {
      const general = page.getByTestId("rs-general-tab");
      const registration = page.getByTestId("rs-userRegistration-tab");
      await page.setViewportSize({ width, height: 900 });
      await waitForLayout(page);
      await expect(registration).not.toBeInViewport();

      await scrollToTab(page, "forward", registration);
      await expect(general).not.toBeInViewport();
      await scrollToTab(page, "back", general);
    });
  }

  test("Scroll back to General at 320px in RTL", async ({ page }) => {
    const general = page.getByTestId("rs-general-tab");
    const registration = page.getByTestId("rs-userRegistration-tab");
    await page.evaluate(() => {
      document.documentElement.dir = "rtl";
    });
    await page.setViewportSize({ width: 320, height: 900 });
    await waitForLayout(page);
    await expect(registration).not.toBeInViewport();

    await scrollToTab(page, "forward", registration);
    await expect(general).not.toBeInViewport();
    await scrollToTab(page, "back", general);
  });

  test("Scroll forward from a wide tab to a narrow tab", async ({ page }) => {
    await page.setViewportSize({ width: 640, height: 900 });
    await waitForLayout(page);
    // Reproduce unequal label widths independently of the browser's fonts.
    await page.addStyleTag({
      content: `
        [role="tablist"][aria-label="realm-settings-tabs"] {
          flex: 0 0 240px;
          > :first-child { flex: 0 0 220px; }
          > :nth-child(2) { flex: 0 0 65px; }
        }
      `,
    });
    const loginTab = page.getByTestId("rs-login-tab");
    await expect(loginTab).not.toBeInViewport({ ratio: 1 });
    await page.getByRole("button", { name: "Scroll forward" }).click();
    await expectTabVisibleAfterScroll(page, loginTab);
    await page.getByRole("button", { name: "Scroll back" }).click();
    await expectTabVisibleAfterScroll(page, page.getByTestId("rs-general-tab"));
  });

  test("Scroll forward reveals the first clipped tab", async ({ page }) => {
    await page.setViewportSize({ width: 640, height: 900 });
    await waitForLayout(page);
    const fixture = await page.locator(tabList).evaluate((list) => {
      const items = Array.from(
        list.querySelectorAll<HTMLElement>(":scope > .pf-v6-c-tabs__item"),
      );
      list.style.flex = "0 0 240px";
      list.style.width = "240px";
      list.style.maxWidth = "240px";
      items.forEach((item, index) => {
        const width = index < 6 ? 30 : index === 6 ? 100 : undefined;
        if (!width) return;
        item.style.flex = `0 0 ${width}px`;
        item.style.width = `${width}px`;
        item.style.minWidth = "0";
        item.style.maxWidth = `${width}px`;
      });
      const bounds = list.getBoundingClientRect();
      const rects = items
        .slice(0, 7)
        .map((item) => item.getBoundingClientRect());
      return {
        listWidth: bounds.width,
        listLeft: bounds.left,
        listRight: bounds.right,
        itemWidths: rects.map((rect) => rect.width),
        sixthLeft: rects[5].left,
        sixthRight: rects[5].right,
        seventhLeft: rects[6].left,
        seventhRight: rects[6].right,
      };
    });
    expect(fixture.listWidth).toBeGreaterThanOrEqual(239.5);
    expect(fixture.listWidth).toBeLessThanOrEqual(240.5);
    for (const width of fixture.itemWidths.slice(0, 6)) {
      expect(width).toBeGreaterThanOrEqual(29.5);
      expect(width).toBeLessThanOrEqual(30.5);
    }
    expect(fixture.itemWidths[6]).toBeGreaterThanOrEqual(99.5);
    expect(fixture.itemWidths[6]).toBeLessThanOrEqual(100.5);
    expect(fixture.sixthLeft).toBeGreaterThanOrEqual(fixture.listLeft - 0.5);
    expect(fixture.sixthRight).toBeLessThanOrEqual(fixture.listRight + 0.5);
    expect(fixture.seventhLeft).toBeGreaterThanOrEqual(fixture.listLeft);
    expect(fixture.seventhLeft).toBeLessThan(fixture.listRight);
    expect(fixture.seventhRight).toBeGreaterThan(fixture.listRight);

    const clipped = page.locator(`${tabList} > .pf-v6-c-tabs__item`).nth(6);
    await expect(clipped).not.toBeInViewport({ ratio: 1 });
    await page.getByRole("button", { name: "Scroll forward" }).click();
    await expectTabVisibleAfterScroll(page, clipped);
  });

  test("Long tab labels wrap within the tab row", async ({ page }) => {
    await page.setViewportSize({ width: 320, height: 900 });
    await waitForLayout(page);
    const result = await page.locator(tabList).evaluate((list) => {
      const item = list.querySelector<HTMLElement>(
        ":scope > .pf-v6-c-tabs__item",
      );
      const link = item?.querySelector<HTMLElement>(".pf-v6-c-tabs__link");
      const title = link?.querySelector<HTMLElement>(
        ".pf-v6-c-tabs__item-text",
      );
      if (!item || !link || !title) throw new Error("tab link not found");
      const listRect = list.getBoundingClientRect();
      const singleLineHeight = link.getBoundingClientRect().height;
      const longLabel = "Benutzerregistrierungseinstellungen";
      const measure = () => {
        const linkRect = link.getBoundingClientRect();
        const items = Array.from(
          list.querySelectorAll<HTMLElement>(":scope > .pf-v6-c-tabs__item"),
        );
        return {
          maxItemWidth: Math.max(
            ...items.map((element) => element.getBoundingClientRect().width),
          ),
          linkRight: linkRect.right,
          linkHeight: linkRect.height,
        };
      };

      // Long label inside the TabTitleText wrapper used by translated tabs.
      title.textContent = longLabel;
      const wrapped = measure();
      // Long label as plain text, without a TabTitleText wrapper.
      link.textContent = longLabel;
      const plain = measure();
      return {
        listWidth: listRect.width,
        listRight: listRect.right,
        singleLineHeight,
        wrapped,
        plain,
      };
    });
    expect(result.wrapped.maxItemWidth).toBeLessThanOrEqual(
      result.listWidth + 0.5,
    );
    expect(result.wrapped.linkRight).toBeLessThanOrEqual(
      result.listRight + 0.5,
    );
    expect(result.wrapped.linkHeight).toBeGreaterThan(
      result.singleLineHeight + 1,
    );
    expect(result.plain.maxItemWidth).toBeLessThanOrEqual(
      result.listWidth + 0.5,
    );
    expect(result.plain.linkRight).toBeLessThanOrEqual(result.listRight + 0.5);
    expect(result.plain.linkHeight).toBeGreaterThan(
      result.singleLineHeight + 1,
    );
  });

  test("Scroll arrows do not move the page vertically", async ({ page }) => {
    await page.setViewportSize({ width: 640, height: 500 });
    await waitForLayout(page);
    const list = page.locator(tabList);
    const main = page.locator(".pf-v6-c-page__main");
    // The General panel is a spinner until its request finishes, so retry until
    // the page is tall enough to clip the top of the tab row by 4px.
    await expect(async () => {
      const clip = await main.evaluate((element, selector) => {
        const list = element.querySelector(selector);
        if (!list) throw new Error("tab list not found");
        const mainTop = element.getBoundingClientRect().top;
        element.scrollTop =
          list.getBoundingClientRect().top - mainTop + element.scrollTop + 4;
        return mainTop - list.getBoundingClientRect().top;
      }, tabList);
      expect(clip).toBeGreaterThanOrEqual(3);
    }).toPass({ intervals: [100], timeout: 10_000 });
    const scrollTop = await main.evaluate((element) => element.scrollTop);
    const scrollLeft = await list.evaluate((element) => element.scrollLeft);

    await page
      .getByRole("button", { name: "Scroll forward" })
      .dispatchEvent("click", { bubbles: true, cancelable: true });
    await expect
      .poll(async () => await list.evaluate((element) => element.scrollLeft))
      .toBeGreaterThan(scrollLeft);
    await waitForScrollToFinish(list);
    expect(await main.evaluate((element) => element.scrollTop)).toBe(scrollTop);
  });

  test("Scroll arrows close the Actions menu", async ({ page }) => {
    await page.setViewportSize({ width: 320, height: 900 });
    await waitForLayout(page);
    await page.getByTestId("action-dropdown").click();
    const menu = page.getByRole("menu");
    await expect(menu).toBeVisible();
    await page.getByRole("button", { name: "Scroll forward" }).click();
    await expect(menu).toBeHidden();
  });
});
