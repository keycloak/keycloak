import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { ValidatedEmail } from "./ValidatedEmail";

vi.mock("react-i18next", () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}));

describe("ValidatedEmail", () => {
  afterEach(cleanup);

  it("shows the email without a warning icon when verified", () => {
    const { container } = render(
      <ValidatedEmail email="a@example.org" emailVerified />,
    );

    expect(screen.getByText("a@example.org")).toBeDefined();
    expect(
      container.querySelector(".keycloak__user-section__email-verified"),
    ).toBeNull();
  });

  it("shows a warning icon when the email is not verified", () => {
    const { container } = render(
      <ValidatedEmail email="a@example.org" emailVerified={false} />,
    );

    expect(screen.getByText("a@example.org")).toBeDefined();
    expect(
      container.querySelector(".keycloak__user-section__email-verified"),
    ).not.toBeNull();
  });
});
