import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { TFunction } from "i18next";
import { FormProvider, useForm, useWatch } from "react-hook-form";
import { afterEach, describe, expect, it } from "vitest";
import { InputType } from "./UserProfileFields";
import { OptionComponent } from "./OptionsComponent";
import { asStringArray, UserFormFields } from "./utils";

const t = ((key: string) => key) as TFunction;

const Value = ({ name }: { name: string }) => (
  <output data-testid="value">
    {JSON.stringify(useWatch({ name: `attributes.${name}` }))}
  </output>
);

const Harness = ({
  attributeName = "roles",
  inputType = "multiselect-checkboxes",
  value,
  defaultValue,
  options = ["admin", "user"],
}: {
  attributeName?: string;
  inputType?: InputType;
  value?: string | string[];
  defaultValue?: string;
  options?: string[];
}) => {
  const form = useForm<UserFormFields>({
    defaultValues: {
      attributes: {
        [attributeName]:
          value !== undefined ? value : asStringArray(defaultValue),
      },
    },
  });

  return (
    <FormProvider {...form}>
      <OptionComponent
        t={t}
        form={form}
        inputType={inputType}
        attribute={{
          name: attributeName,
          displayName: attributeName,
          required: false,
          readOnly: false,
          defaultValue,
          validators: {
            options: { options },
          },
          annotations: {
            inputType,
          },
        }}
      />
      <Value name={attributeName} />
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

  it("namespaces option ids by attribute name", () => {
    render(
      <>
        <Harness attributeName="accepted" options={["yes", "no"]} />
        <Harness attributeName="confirmed" options={["yes", "no"]} />
      </>,
    );

    expect(document.getElementById("accepted-yes")).not.toBeNull();
    expect(document.getElementById("confirmed-yes")).not.toBeNull();
    expect(document.querySelectorAll("#accepted-yes")).toHaveLength(1);
    expect(document.querySelectorAll("#confirmed-yes")).toHaveLength(1);
  });
});

describe("OptionComponent select-radiobuttons", () => {
  afterEach(cleanup);

  it("checks only the first stored value for radios", () => {
    render(
      <Harness
        inputType="select-radiobuttons"
        value={["admin", "user"]}
        options={["admin", "user"]}
      />,
    );

    expect((screen.getByTestId("admin") as HTMLInputElement).checked).toBe(
      true,
    );
    expect((screen.getByTestId("user") as HTMLInputElement).checked).toBe(
      false,
    );
  });
});
