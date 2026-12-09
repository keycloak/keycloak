/**
 * @vitest-environment jsdom
 */
import { act, cleanup, render, screen } from "@testing-library/react";
import { FormProvider, useForm, UseFormReturn } from "react-hook-form";
import { afterEach, describe, expect, it, vi } from "vitest";
import { KeyValueInput } from "./KeyValueInput";

vi.mock("react-i18next", () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}));

type Attributes = { attributes: { key: string; value: string }[] };

const renderInput = (): UseFormReturn<Attributes> => {
  let form: UseFormReturn<Attributes> | undefined;
  const Harness = () => {
    form = useForm<Attributes>({
      defaultValues: { attributes: [{ key: "a", value: "b" }] },
    });
    return (
      <FormProvider {...form}>
        <KeyValueInput name="attributes" />
      </FormProvider>
    );
  };
  render(<Harness />);
  if (!form) throw new Error("form not initialised");
  return form;
};

const setError = (
  form: UseFormReturn<Attributes>,
  field: "key" | "value",
  error: { type: string; message?: string },
) => {
  act(() => {
    form.setError(`attributes.0.${field}`, error);
  });
};

describe("KeyValueInput error messages", () => {
  afterEach(cleanup);

  it("shows the specific message of a key error instead of the generic one", () => {
    const form = renderInput();

    setError(form, "key", { type: "manual", message: "Specific" });

    expect(screen.getByText("Specific")).toBeTruthy();
    expect(screen.queryByText("keyError")).toBeNull();
  });

  it("shows the generic key message when the key error has no message", () => {
    const form = renderInput();

    setError(form, "key", { type: "required" });

    expect(screen.getByText("keyError")).toBeTruthy();
  });

  it("shows the specific message of a value error instead of the generic one", () => {
    const form = renderInput();

    setError(form, "value", { type: "manual", message: "Specific value" });

    expect(screen.getByText("Specific value")).toBeTruthy();
    expect(screen.queryByText("valueError")).toBeNull();
  });

  it("shows the generic value message when the value error has no message", () => {
    const form = renderInput();

    setError(form, "value", { type: "required" });

    expect(screen.getByText("valueError")).toBeTruthy();
  });
});
