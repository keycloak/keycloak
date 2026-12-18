import KeycloakAdminClient, {
  type DpopAwareFetch,
} from "@keycloak/keycloak-admin-client";
import {
  createKeycloakFetch,
  createNamedContext,
  KeycloakSpinner,
  useEnvironment,
  useRequiredContext,
} from "@keycloak/keycloak-ui-shared";
import type Keycloak from "keycloak-js";
import { PropsWithChildren, useEffect, useState } from "react";
import type { Environment } from "./environment-types";

/** Admin Console client always constructed with a DPoP-aware fetch. */
export type AdminClient = KeycloakAdminClient<DpopAwareFetch>;

export type AdminClientProps = {
  keycloak: Keycloak;
  adminClient: AdminClient;
};

export const AdminClientContext = createNamedContext<
  AdminClientProps | undefined
>("AdminClientContext", undefined);

export const useAdminClient = () => useRequiredContext(AdminClientContext);

export async function initAdminClient(
  keycloak: Keycloak,
  environment: Environment,
) {
  const adminClient = new KeycloakAdminClient({
    fetch: createKeycloakFetch(keycloak),
  });

  adminClient.setConfig({ realmName: environment.realm });

  adminClient.baseUrl = environment.adminBaseUrl;
  adminClient.registerTokenProvider({
    async getAccessToken() {
      try {
        await keycloak.updateToken(5);
      } catch {
        await keycloak.login();
      }

      return keycloak.token;
    },
  });

  return adminClient;
}

export const AdminClientProvider = ({ children }: PropsWithChildren) => {
  const { keycloak, environment } = useEnvironment<Environment>();
  const [adminClient, setAdminClient] = useState<AdminClient>();

  useEffect(() => {
    const init = async () => {
      const client = await initAdminClient(keycloak, environment);
      setAdminClient(client);
    };
    init().catch(console.error);
  }, [environment, keycloak]);

  if (!adminClient) return <KeycloakSpinner />;
  return (
    <AdminClientContext.Provider value={{ keycloak, adminClient }}>
      {children}
    </AdminClientContext.Provider>
  );
};
