import {
  Component,
  type ComponentType,
  type FunctionComponent,
  type GetDerivedStateFromError,
  type ReactNode,
  useContext,
  useEffect,
  useRef,
} from "react";
import { createNamedContext } from "./createNamedContext";
import { useRequiredContext } from "./useRequiredContext";

export interface ErrorBoundaryContextValue {
  error?: Error;
  showBoundary: (error?: Error) => void;
  /** Registers an ErrorBoundaryFallback; returns an unregister function. */
  registerFallback: () => () => void;
}

const ErrorBoundaryContext = createNamedContext<
  ErrorBoundaryContextValue | undefined
>("ErrorBoundaryContext", undefined);

export const useErrorBoundary = () => useRequiredContext(ErrorBoundaryContext);

/** Returns the error boundary when present; otherwise `undefined`. */
export const useOptionalErrorBoundary = () => useContext(ErrorBoundaryContext);

export interface ErrorBoundaryProviderProps {
  children: ReactNode;
}

export interface ErrorBoundaryProviderState {
  error?: Error;
}

export class ErrorBoundaryProvider extends Component<
  ErrorBoundaryProviderProps,
  ErrorBoundaryProviderState
> {
  state: ErrorBoundaryProviderState = {};
  #fallbackCount = 0;

  static getDerivedStateFromError: GetDerivedStateFromError<
    ErrorBoundaryProviderProps,
    ErrorBoundaryProviderState
  > = (error) => {
    return { error };
  };

  showBoundary = (error?: Error) => {
    this.setState({ error });
  };

  registerFallback = () => {
    this.#fallbackCount += 1;
    return () => {
      this.#fallbackCount = Math.max(0, this.#fallbackCount - 1);
    };
  };

  render() {
    // Without a mounted ErrorBoundaryFallback, rethrow so hosts and router
    // error boundaries still see the failure instead of a stuck spinner.
    if (this.state.error && this.#fallbackCount === 0) {
      throw this.state.error;
    }

    return (
      <ErrorBoundaryContext.Provider
        value={{
          error: this.state.error,
          showBoundary: this.showBoundary,
          registerFallback: this.registerFallback,
        }}
      >
        {this.props.children}
      </ErrorBoundaryContext.Provider>
    );
  }
}

export interface FallbackProps {
  error: Error;
}

export interface ErrorBoundaryFallbackProps {
  fallback: ComponentType<FallbackProps>;
  children: ReactNode;
}

export const ErrorBoundaryFallback: FunctionComponent<
  ErrorBoundaryFallbackProps
> = ({ children, fallback: FallbackComponent }) => {
  const { error, registerFallback } = useErrorBoundary();
  const unregisterRef = useRef<(() => void) | undefined>(undefined);

  // Register synchronously during render so async failures after mount see the
  // fallback before showBoundary re-renders the provider.
  if (!unregisterRef.current) {
    unregisterRef.current = registerFallback();
  }

  useEffect(() => {
    return () => {
      unregisterRef.current?.();
      unregisterRef.current = undefined;
    };
  }, []);

  if (error) {
    return <FallbackComponent error={error} />;
  }

  return children;
};
