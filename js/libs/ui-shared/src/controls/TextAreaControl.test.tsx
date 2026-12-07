import { cleanup, render, screen } from "@testing-library/react";
import { FormProvider, useForm } from "react-hook-form";
import { afterEach, describe, expect, it } from "vitest";
import { TextAreaControl } from "./TextAreaControl";

const Harness = ({ helperText }: { helperText?: string }) => {
  const form = useForm({ defaultValues: { description: "text" } });
  return (
    <FormProvider {...form}>
      <TextAreaControl
        name="description"
        label="Description"
        helperText={helperText}
      />
    </FormProvider>
  );
};

describe("TextAreaControl", () => {
  afterEach(cleanup);

  it("shows the helper text below the field", () => {
    render(<Harness helperText="Shown as Offline access" />);

    expect(screen.getByText("Shown as Offline access")).toBeTruthy();
  });

  it("does not pass the helper text to the text area", () => {
    render(<Harness helperText="Shown as Offline access" />);

    expect(screen.getByRole("textbox").getAttribute("helpertext")).toBeNull();
  });

  it("renders no helper text when none is given", () => {
    const { container } = render(<Harness />);

    expect(container.querySelector(".pf-v5-c-helper-text")).toBeNull();
    expect(
      screen.getByRole("textbox").getAttribute("aria-describedby"),
    ).toBeNull();
  });

  it("describes the text area with the helper text", () => {
    render(<Harness helperText="Shown as Offline access" />);

    expect(screen.getByRole("textbox").getAttribute("aria-describedby")).toBe(
      "description-helper",
    );
    expect(
      document.getElementById("description-helper")?.textContent,
    ).toContain("Shown as Offline access");
  });
});
