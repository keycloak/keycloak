import {
  ErrorBoundaryProvider,
  KeycloakDataTable,
  ListEmptyState,
  useEnvironment,
} from "@keycloak/keycloak-ui-shared";
import { Stack, StackItem, Title } from "@patternfly/react-core";
import { useEffect, useState } from "react";
import { useTranslation } from "react-i18next";
import { getVerifiableCredentials } from "../api/methods";
import { UserVerifiableCredentialRepresentation } from "../api/representations";
import { Page } from "../components/page/Page";
import { formatDate, FORMAT_DATE_ONLY } from "../utils/formatDate";
import { CredentialActions } from "./CredentialActions";

export const VerifiableCredentials = () => {
  const { t, i18n } = useTranslation();
  const formatCredentialDate = (date?: number) =>
    date
      ? formatDate(new Date(date), i18n.resolvedLanguage, FORMAT_DATE_ONLY)
      : "—";
  const context = useEnvironment();
  const [credentials, setCredentials] = useState<
    UserVerifiableCredentialRepresentation[]
  >([]);

  const [key, setKey] = useState(1);
  const refresh = () => setKey((key) => key + 1);

  useEffect(() => {
    const controller = new AbortController();

    async function fetchCredentials() {
      try {
        const data = await getVerifiableCredentials({
          signal: controller.signal,
          context,
        });
        setCredentials(data);
      } catch (error) {
        console.error("Error fetching verifiable credentials:", error);
        setCredentials([]);
      }
    }

    void fetchCredentials();
    return () => controller.abort();
  }, [key, context]);

  return (
    <Page
      title={t("verifiableCredentials")}
      description={t("verifiableCredentialsDescription")}
    >
      <Stack hasGutter>
        <StackItem>
          <Title headingLevel="h2" className="pf-v6-u-mb-lg" size="xl">
            {t("myVerifiableCredentials")}
          </Title>
          <ErrorBoundaryProvider>
            <KeycloakDataTable
              id="verifiable-credentials"
              ariaLabelKey="verifiableCredentials"
              compactToolbar
              loader={credentials}
              columns={[
                { name: "credentialScopeName" },
                {
                  name: "createdDate",
                  displayKey: "credentialCreatedDate",
                  cellRenderer: ({ createdDate }) =>
                    formatCredentialDate(createdDate),
                },
                {
                  name: "updatedDate",
                  displayKey: "credentialUpdatedDate",
                  cellRenderer: ({ updatedDate }) =>
                    formatCredentialDate(updatedDate),
                },
                {
                  name: "action",
                  cellRenderer: (credential) => (
                    <CredentialActions
                      key={credential.credentialScopeName}
                      credential={credential}
                      refresh={refresh}
                    />
                  ),
                },
              ]}
              emptyState={
                <ListEmptyState
                  message={t("noVerifiableCredentials")}
                  instructions={null}
                />
              }
            />
          </ErrorBoundaryProvider>
        </StackItem>
      </Stack>
    </Page>
  );
};

export default VerifiableCredentials;
