import {
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
} from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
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

const USERS = [
  { id: "1", username: "alice" },
  { id: "2", username: "bob" },
  { id: "3", username: "carol" },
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
  afterEach(() => {
    cleanup();
    localStorage.clear();
  });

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

  it("does not select a row twice when selecting all rows", async () => {
    const onSelect = vi.fn();
    render(
      <ErrorBoundaryProvider>
        <KeycloakDataTable
          ariaLabelKey="users"
          loader={USERS}
          columns={[{ name: "username" }]}
          canSelectAll
          onSelect={onSelect}
        />
      </ErrorBoundaryProvider>,
    );
    await screen.findByText("alice");

    fireEvent.click(screen.getByRole("checkbox", { name: "Select row 1" }));
    fireEvent.click(screen.getByRole("checkbox", { name: "Select all rows" }));

    expect(onSelect).toHaveBeenLastCalledWith([USERS[1], USERS[0], USERS[2]]);
  });

  it("keeps the selection of other pages when selecting all rows", async () => {
    localStorage.setItem("pageSize", "2");
    const onSelect = vi.fn();
    render(
      <ErrorBoundaryProvider>
        <KeycloakDataTable
          ariaLabelKey="users"
          loader={USERS}
          columns={[{ name: "username" }]}
          canSelectAll
          onSelect={onSelect}
        />
      </ErrorBoundaryProvider>,
    );
    await screen.findByText("alice");

    fireEvent.click(screen.getByRole("checkbox", { name: "Select row 0" }));
    fireEvent.click(
      screen.getAllByRole("button", { name: "Go to next page" })[0],
    );
    await screen.findByText("carol");
    fireEvent.click(screen.getByRole("checkbox", { name: "Select all rows" }));

    expect(onSelect).toHaveBeenLastCalledWith([USERS[0], USERS[2]]);
  });
});
