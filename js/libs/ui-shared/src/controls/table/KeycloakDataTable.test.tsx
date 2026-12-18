import {
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
} from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import {
  ErrorBoundaryFallback,
  ErrorBoundaryProvider,
  type FallbackProps,
} from "../../utils/ErrorBoundary";
import { KeycloakDataTable } from "./KeycloakDataTable";

type Profile = {
  name: string;
  description?: string;
  executors: { executor: string; configuration: Record<string, unknown> }[];
};

/**
 * A client profile as the Profiles tab receives it, with an executor whose
 * multivalued config property was stored with a null entry.
 */
const PROFILES: Profile[] = [
  {
    name: "my-profile",
    description: "test",
    executors: [
      { executor: "my-executor", configuration: { "allowed-ips": [null] } },
    ],
  },
  {
    name: "other-profile",
    executors: [
      { executor: "my-executor", configuration: { "allowed-ips": null } },
    ],
  },
];

const NameLink = ({ name }: Profile) => <a href="#">{name}</a>;

const Fallback = ({ error }: FallbackProps) => (
  <p role="alert">{error.message}</p>
);

const search = (value: string) => {
  const input = screen.getByRole<HTMLInputElement>("textbox");
  fireEvent.change(input, { target: { value } });
  fireEvent.keyDown(input, { key: "Enter" });
};

describe("KeycloakDataTable", () => {
  afterEach(cleanup);

  it("searches rows that contain null values", async () => {
    render(
      <ErrorBoundaryProvider>
        <ErrorBoundaryFallback fallback={Fallback}>
          <KeycloakDataTable
            ariaLabelKey="profiles"
            searchPlaceholderKey="search"
            loader={PROFILES}
            columns={[
              { name: "name", cellRenderer: NameLink },
              { name: "description" },
            ]}
          />
        </ErrorBoundaryFallback>
      </ErrorBoundaryProvider>,
    );
    await screen.findByText("my-profile");

    search("my-profile");

    await waitFor(() => expect(screen.queryByText("other-profile")).toBeNull());
    expect(screen.queryByRole("alert")).toBeNull();
    expect(screen.getByText("my-profile")).toBeTruthy();
  });
});
