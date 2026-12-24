import {
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
} from "@testing-library/react";
import { PropsWithChildren } from "react";
import { FormProvider, useForm } from "react-hook-form";
import { afterEach, describe, expect, it } from "vitest";
import { TextControl } from "./TextControl";

const Form = ({ children }: PropsWithChildren) => {
  const form = useForm({ mode: "onBlur" });
  return <FormProvider {...form}>{children}</FormProvider>;
};

describe("TextControl", () => {
  afterEach(cleanup);

  it("adds and removes the error without losing other descriptions", async () => {
    render(
      <Form>
        <span id="hint">Public name</span>
        <TextControl
          name="username"
          label="Username"
          aria-describedby="hint"
          helperText="Use lowercase"
          rules={{ required: "Enter a username" }}
        />
      </Form>,
    );

    const input = screen.getByRole("textbox", { name: "Username" });
    expect(input.id).toBe("username");
    const description = input.getAttribute("aria-describedby");

    fireEvent.blur(input);
    expect(
      await screen.findByRole("textbox", {
        description: /Public name Use lowercase Enter a username/,
      }),
    ).toBe(input);
    expect(input.getAttribute("aria-invalid")).toBe("true");

    fireEvent.change(input, { target: { value: "alice" } });
    fireEvent.blur(input);
    await waitFor(() =>
      expect(screen.queryByText("Enter a username")).toBeNull(),
    );
    expect(input.getAttribute("aria-invalid")).toBe("false");
    expect(input.getAttribute("aria-describedby")).toBe(description);
    expect(
      screen.getByRole("textbox", { description: "Public name Use lowercase" }),
    ).toBe(input);
  });

  it("keeps errors separate for fields with the same name in different forms", async () => {
    render(
      <>
        <Form>
          <TextControl
            name="name"
            id="first"
            label="First"
            rules={{ required: "Enter first" }}
          />
        </Form>
        <Form>
          <TextControl
            name="name"
            id="second"
            label="Second"
            rules={{ required: "Enter second" }}
          />
        </Form>
      </>,
    );

    const first = screen.getByRole("textbox", { name: "First" });
    const second = screen.getByRole("textbox", { name: "Second" });
    expect(first.id).toBe("first");
    expect(second.id).toBe("second");
    expect(first.hasAttribute("aria-describedby")).toBe(false);

    fireEvent.blur(first);
    fireEvent.blur(second);
    expect(
      await screen.findByRole("textbox", { description: /Enter first/ }),
    ).toBe(first);
    expect(
      await screen.findByRole("textbox", { description: /Enter second/ }),
    ).toBe(second);
  });
});
