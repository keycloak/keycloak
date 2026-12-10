import { cleanup, render, screen } from "@testing-library/react";
import { FormProvider, useForm } from "react-hook-form";
import { afterEach, describe, expect, it } from "vitest";
import { TextControl } from "./TextControl";

const Harness = ({
  helperText,
  describedBy,
}: {
  helperText?: string;
  describedBy?: string;
}) => {
  const form = useForm({ defaultValues: { name: "text" } });
  return (
    <FormProvider {...form}>
      <TextControl
        name="name"
        label="Name"
        helperText={helperText}
        aria-describedby={describedBy}
      />
    </FormProvider>
  );
};

describe("TextControl", () => {
  afterEach(cleanup);

  it("describes the input with the helper text", () => {
    render(<Harness helperText="Shown as Offline access" />);

    expect(screen.getByRole("textbox").getAttribute("aria-describedby")).toBe(
      "name-helper",
    );
    expect(document.getElementById("name-helper")?.textContent).toContain(
      "Shown as Offline access",
    );
  });

  it("keeps a description the caller gives", () => {
    render(<Harness helperText="Shown as Offline access" describedBy="hint" />);

    expect(screen.getByRole("textbox").getAttribute("aria-describedby")).toBe(
      "hint name-helper",
    );
  });

  it("sets no description without helper text", () => {
    render(<Harness />);

    expect(
      screen.getByRole("textbox").getAttribute("aria-describedby"),
    ).toBeNull();
  });
});
