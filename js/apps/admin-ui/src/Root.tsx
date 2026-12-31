import { useState } from "react";
import { createBrowserRouter, RouterProvider } from "react-router-dom";
import { App } from "./App";
import { routes } from "./routes";

type RootProps = {
  basename: string;
};

export const Root = ({ basename }: RootProps) => {
  // Create the router once after authentication has already cleaned the URL.
  // Creating it in main.tsx (before KeycloakProvider) would capture stale
  // OAuth callback search params that setSearchParams can later restore.
  const [router] = useState(() =>
    createBrowserRouter(
      [
        {
          path: "/",
          element: <App />,
          children: routes,
        },
      ],
      { basename },
    ),
  );

  return <RouterProvider router={router} />;
};
