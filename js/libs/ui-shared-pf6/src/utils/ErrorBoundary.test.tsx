/**
 * @vitest-environment jsdom
 */
import { act, cleanup, render, screen, within } from "@testing-library/react";
import { Component, type ReactNode, useEffect } from "react";
import { afterEach, describe, expect, it, vi } from "vitest";
import {
  ErrorBoundaryFallback,
  ErrorBoundaryProvider,
  useErrorBoundary,
} from "./ErrorBoundary";

afterEach(() => {
  cleanup();
});

class HostErrorBoundary extends Component<
  { children: ReactNode },
  { error?: Error }
> {
  state: { error?: Error } = {};

  static getDerivedStateFromError(error: Error) {
    return { error };
  }

  render() {
    if (this.state.error) {
      return (
        <div data-testid="host-error">host:{this.state.error.message}</div>
      );
    }
    return this.props.children;
  }
}

const BoomOnClick = () => {
  const { showBoundary } = useErrorBoundary();
  return (
    <button type="button" onClick={() => showBoundary(new Error("api failed"))}>
      fail
    </button>
  );
};

const AsyncBoom = () => {
  const { showBoundary } = useErrorBoundary();
  useEffect(() => {
    showBoundary(new Error("api failed"));
  }, [showBoundary]);
  return <div>loading</div>;
};

describe("ErrorBoundaryProvider", () => {
  it("propagates async failures to a host boundary when no fallback is mounted", () => {
    const consoleError = vi.spyOn(console, "error").mockImplementation(vi.fn());

    const { container } = render(
      <HostErrorBoundary>
        <ErrorBoundaryProvider>
          <AsyncBoom />
        </ErrorBoundaryProvider>
      </HostErrorBoundary>,
    );

    expect(within(container).getByTestId("host-error").textContent).toBe(
      "host:api failed",
    );
    consoleError.mockRestore();
  });

  it("renders the Keycloak fallback when one is mounted", () => {
    const consoleError = vi.spyOn(console, "error").mockImplementation(vi.fn());

    const { container } = render(
      <HostErrorBoundary>
        <ErrorBoundaryProvider>
          <ErrorBoundaryFallback
            fallback={({ error }) => (
              <div data-testid="kc-fallback">fallback:{error.message}</div>
            )}
          >
            <BoomOnClick />
          </ErrorBoundaryFallback>
        </ErrorBoundaryProvider>
      </HostErrorBoundary>,
    );

    act(() => {
      screen.getByRole("button", { name: "fail" }).click();
    });

    expect(within(container).getByTestId("kc-fallback").textContent).toBe(
      "fallback:api failed",
    );
    expect(within(container).queryByTestId("host-error")).toBeNull();
    consoleError.mockRestore();
  });
});
