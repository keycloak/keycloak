import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { TFunction } from "i18next";
import { FormProvider, useForm, useWatch } from "react-hook-form";
import { afterEach, describe, expect, it } from "vitest";
import { OptionComponent } from "./OptionsComponent";
import { asStringArray, UserFormFields } from "./utils";

const t = ((key: string) => key) as TFunction;

const Value = () => (
  <output data-testid="value">
    {JSON.stringify(useWatch({ name: "attributes.roles" }))}
  </output>
);

const Harness = ({
  value,
  defaultValue,
}: {
  value?: string | string[];
  defaultValue?: string;
}) => {
  const form = useForm<UserFormFields>({
    defaultValues: {
      attributes: {
        roles: value !== undefined ? value : asStringArray(defaultValue),
      },
    },
  });

  return (
    <FormProvider {...form}>
      <OptionComponent
        t={t}
        form={form}
        inputType="multiselect-checkboxes"
        attribute={{
          name: "roles",
          displayName: "Roles",
          required: false,
          readOnly: false,
          defaultValue,
          validators: {
            options: { options: ["admin", "user"] },
          },
          annotations: {
            inputType: "multiselect-checkboxes",
          },
        }}
      />
      <Value />
    </FormProvider>
  );
};

const formValue = () => screen.getByTestId("value").textContent;

describe("OptionComponent multiselect-checkboxes", () => {
  afterEach(cleanup);

  it("normalizes a string default and supports select/deselect", () => {
    render(<Harness defaultValue="admin" />);

    expect(formValue()).toBe('["admin"]');
    expect((screen.getByTestId("admin") as HTMLInputElement).checked).toBe(
      true,
    );

    fireEvent.click(screen.getByTestId("user"));
    expect(formValue()).toBe('["admin","user"]');

    fireEvent.click(screen.getByTestId("admin"));
    expect(formValue()).toBe('["user"]');
  });

  it("does not split a string value into characters when selecting another option", () => {
    render(<Harness value="admin" />);

    fireEvent.click(screen.getByTestId("user"));
    expect(formValue()).toBe('["admin","user"]');
  });
});
