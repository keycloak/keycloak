import {
  ErrorPage,
  useAlerts,
  useEnvironment,
  KeycloakContext,
} from "@keycloak/keycloak-ui-shared";
import { AlertVariant, Page, Spinner } from "@patternfly/react-core";
import { Suspense, useEffect, useState } from "react";
import { useTranslation } from "react-i18next";
import {
  createBrowserRouter,
  Navigate,
  Outlet,
  RouteObject,
  RouterProvider,
} from "react-router-dom";
import fetchContentJson from "../content/fetchContent";
import { type AccountEnvironment } from "..";
import { usePromise } from "../utils/usePromise";
import { Header } from "./Header";
import { MenuItem, PageNav } from "./PageNav";
import { ContentRoute, routes } from "../routes";

function mapRoutes(
  context: KeycloakContext<AccountEnvironment>,
  content: MenuItem[],
): RouteObject[] {
  return content
    .map((item) => {
      if ("children" in item) {
        return mapRoutes(context, item.children);
      }

      // Do not add route disabled via feature flags
      if (item.isVisible && !context.environment.features[item.isVisible]) {
        return null;
      }

      // Custom content is rendered by ContentRoute. Adding an exact route for
      // every custom item here would shadow the generic content/:componentId
      // route with an element that cannot be resolved from the built-in routes.
      if (item.modulePath) {
        return null;
      }

      return {
        ...item,
        element:
          "path" in item
            ? routes.find((r) => r.path === (item.id ?? item.path))?.element
            : undefined,
      };
    })
    .filter((item) => !!item)
    .flat();
}

function CatchAllRedirect() {
  const { t } = useTranslation();
  const { addAlert } = useAlerts();

  useEffect(() => {
    addAlert(t("pageNotFound"), AlertVariant.warning);
  }, [addAlert, t]);

  return <Navigate to=".." replace />;
}

export const Root = () => {
  const { t } = useTranslation();
  const context = useEnvironment<AccountEnvironment>();
  const { subscribeActionUpdate } = context;
  const { addAlert } = useAlerts();
  const [content, setContent] = useState<RouteObject[]>();

  useEffect(() => {
    return subscribeActionUpdate((update) => {
      if (update.status === "success" && update.action === "UPDATE_PASSWORD") {
        addAlert(t("accountPasswordUpdatedMessage"));
      }
    });
  }, [subscribeActionUpdate, addAlert, t]);

  usePromise(
    (signal) => fetchContentJson({ signal, context }),
    (content) => {
      setContent([
        {
          path: decodeURIComponent(
            new URL(context.environment.baseUrl).pathname,
          ),
          element: (
            <Page header={<Header />} sidebar={<PageNav />} isManagedSidebar>
              <Suspense
                fallback={
                  <Spinner
                    aria-label={t("spinnerLoading")}
                    aria-valuetext={t("spinnerLoading")}
                  />
                }
              >
                <Outlet />
              </Suspense>
            </Page>
          ),
          errorElement: <ErrorPage />,
          children: [
            ...mapRoutes(context, content),
            ContentRoute,
            { path: "*", element: <CatchAllRedirect /> },
          ],
        },
      ]);
    },
  );

  if (!content) {
    return (
      <Spinner
        aria-label={t("spinnerLoading")}
        aria-valuetext={t("spinnerLoading")}
      />
    );
  }
  return <RouterProvider router={createBrowserRouter(content)} />;
};
