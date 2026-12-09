/**
 * @vitest-environment jsdom
 */
import {
  act,
  cleanup,
  fireEvent,
  render,
  screen,
} from "@testing-library/react";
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

const FILTERED = ["hidden"];

const renderFiltered = (
  keepActiveRowsVisible: boolean,
): UseFormReturn<Attributes> => {
  let form: UseFormReturn<Attributes> | undefined;
  const Harness = () => {
    form = useForm<Attributes>({
      defaultValues: {
        attributes: [
          { key: "hidden", value: "h" },
          { key: "", value: "" },
        ],
      },
    });
    return (
      <FormProvider {...form}>
        <KeyValueInput
          name="attributes"
          filterKeys={FILTERED}
          keepActiveRowsVisible={keepActiveRowsVisible}
        />
      </FormProvider>
    );
  };
  render(<Harness />);
  if (!form) throw new Error("form not initialised");
  return form;
};

const typeKeyOfLastRow = (key: string) => {
  const input = screen.getAllByTestId("attributes-key").at(-1)!;
  fireEvent.focus(input);
  fireEvent.change(input, { target: { value: key } });
};

describe("KeyValueInput filtered rows", () => {
  afterEach(cleanup);

  it("hides a row typed to a filtered key by default", () => {
    renderFiltered(false);

    typeKeyOfLastRow("hidden");

    expect(screen.queryAllByTestId("attributes-key")).toHaveLength(0);
  });

  it("keeps a focused row typed to a filtered key with keepActiveRowsVisible", () => {
    renderFiltered(true);

    typeKeyOfLastRow("hidden");

    const keys = screen.getAllByTestId("attributes-key");
    expect(keys).toHaveLength(1);
    expect((keys[0] as HTMLInputElement).value).toBe("hidden");
  });

  it("shows a filtered row in error with keepActiveRowsVisible", () => {
    const form = renderFiltered(true);

    act(() => {
      form.setError("attributes.0.value", { type: "manual", message: "Bad" });
    });

    expect(screen.getAllByTestId("attributes-key")).toHaveLength(2);
    expect(screen.getByText("Bad")).toBeTruthy();
  });
});
