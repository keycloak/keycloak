import {
  cleanup,
  fireEvent,
  render,
  screen,
  within,
} from "@testing-library/react";
import { TFunction } from "i18next";
import { FormProvider, useForm, useWatch } from "react-hook-form";
import { afterEach, describe, expect, it } from "vitest";
import { SelectComponent } from "./SelectComponent";
import { asStringArray, UserFormFields } from "./utils";

const t = ((key: string) => key) as TFunction;

const Value = ({ name = "attributes.l2" }: { name?: string }) => (
  <output data-testid="value">
    {JSON.stringify(useWatch({ name: name as "attributes.l2" }))}
  </output>
);

const Harness = ({
  value,
  defaultValue,
  validators = {
    options: { options: ["ops", "foo"] },
  },
  annotations = {
    inputType: "multiselect",
    inputOptionLabels: {
      ops: "OPS56",
      foo: "FOO",
    },
  },
}: {
  value?: string | string[];
  defaultValue?: string;
  validators?: Record<string, unknown>;
  annotations?: Record<string, unknown>;
}) => {
  const form = useForm<UserFormFields>({
    defaultValues:
      value === undefined
        ? { attributes: { l2: asStringArray(defaultValue) } }
        : { attributes: { l2: value } },
  });

  return (
    <FormProvider {...form}>
      <SelectComponent
        t={t}
        form={form}
        inputType="multiselect"
        attribute={{
          name: "l2",
          displayName: "L2",
          required: false,
          readOnly: false,
          defaultValue,
          validators,
          annotations,
        }}
      />
      <Value />
    </FormProvider>
  );
};

const formValue = () => screen.getByTestId("value").textContent;
const chipGroup = () => document.querySelector(".pf-v5-c-chip-group")!;
const removeChip = () =>
  fireEvent.click(
    within(chipGroup() as HTMLElement).getByRole("button", {
      name: /close/i,
    }),
  );

describe("SelectComponent multiselect chips", () => {
  afterEach(cleanup);

  it("shows the option label on the chip", () => {
    render(<Harness value={["ops"]} />);

    expect(within(chipGroup() as HTMLElement).getByText("OPS56")).toBeTruthy();
    expect(formValue()).toBe('["ops"]');
  });

  it("removes the selected option key when the chip is cleared", () => {
    render(<Harness value={["ops"]} />);

    removeChip();

    expect(chipGroup()).toBeNull();
    expect(formValue()).toBe("[]");
  });

  it("does not add the label string when clearing a labeled chip", () => {
    render(<Harness value={["ops"]} />);

    removeChip();

    expect(formValue()).not.toContain("OPS56");
    expect(formValue()).toBe("[]");
  });

  it("normalizes a string default so deselect keeps an array", () => {
    render(<Harness defaultValue="ops" />);

    expect(formValue()).toBe('["ops"]');
    removeChip();
    expect(formValue()).toBe("[]");
  });

  it("resolves options from inputOptionsFromValidation", () => {
    render(
      <Harness
        value={[]}
        validators={{
          custom: { options: ["alpha", "beta"] },
        }}
        annotations={{
          inputType: "multiselect",
          inputOptionsFromValidation: "custom",
        }}
      />,
    );

    fireEvent.click(screen.getByRole("button"));
    expect(screen.getByText("alpha")).toBeTruthy();
    expect(screen.getByText("beta")).toBeTruthy();
  });
});
