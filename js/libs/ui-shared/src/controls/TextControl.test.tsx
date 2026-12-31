import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { FormProvider, useForm, useWatch } from "react-hook-form";
import { afterEach, describe, expect, it } from "vitest";
import { TextControl } from "./TextControl";

const Value = () => (
  <output data-testid="value">
    {JSON.stringify(useWatch({ name: "name" }))}
  </output>
);

const Harness = ({ value = "", type }: { value?: string; type?: string }) => {
  const form = useForm({ defaultValues: { name: value } });
  return (
    <FormProvider {...form}>
      <TextControl name="name" label="Name" type={type} />
      <Value />
    </FormProvider>
  );
};

const input = () => screen.getByTestId<HTMLInputElement>("name");
const formValue = () => screen.getByTestId("value").textContent;
const type = (value: string) =>
  fireEvent.change(input(), { target: { value } });

describe("TextControl", () => {
  afterEach(cleanup);

  it("removes surrounding white-space when the field loses focus", () => {
    render(<Harness />);

    type("  my realm \t");
    fireEvent.blur(input());

    expect(input().value).toBe("my realm");
    expect(formValue()).toBe('"my realm"');
  });

  it("keeps white-space while the user is still typing", () => {
    render(<Harness />);

    type("my ");

    expect(input().value).toBe("my ");
  });

  it("keeps white-space inside the value", () => {
    render(<Harness />);

    type("my  realm");
    fireEvent.blur(input());

    expect(input().value).toBe("my  realm");
  });

  it("reduces a value of only white-space to an empty one", () => {
    render(<Harness />);

    type("   ");
    fireEvent.blur(input());

    expect(formValue()).toBe('""');
  });

  it("leaves a stored value alone until the field is used", () => {
    render(<Harness value=" stored " />);

    expect(input().value).toBe(" stored ");
  });

  it("does not trim a password", () => {
    render(<Harness type="password" />);

    type(" secret ");
    fireEvent.blur(input());

    expect(formValue()).toBe('" secret "');
  });
});
