import {
  useEnvironment,
  type FallbackProps,
} from "@keycloak/keycloak-ui-shared";
import {
  Button,
  Content,
  Modal,
  ModalBody,
  ModalFooter,
  ModalHeader,
  ModalVariant,
  Page,
} from "@patternfly/react-core";
import { useTranslation } from "react-i18next";
import { ApiError } from "../api/parse-response";

function getHttpStatus(error: Error): number | undefined {
  if (error instanceof ApiError) {
    return error.status;
  }

  if ("status" in error && typeof error.status === "number") {
    return error.status;
  }

  return undefined;
}

export const ErrorRenderer = ({ error }: FallbackProps) => {
  const { t } = useTranslation();
  const { keycloak } = useEnvironment();
  const status = getHttpStatus(error);
  const isPermissionError = status === 401 || status === 403;
  const title = t(isPermissionError ? "forbidden" : "somethingWentWrong");

  console.error(error);

  return (
    <Page>
      <Modal variant={ModalVariant.small} isOpen aria-label={title}>
        <ModalHeader title={title} titleIconVariant="danger" />
        <ModalBody>
          <Content>
            <Content component="p">
              {t(
                isPermissionError
                  ? "needAccessRights"
                  : "somethingWentWrongDescription",
              )}
            </Content>
          </Content>
        </ModalBody>
        <ModalFooter>
          {isPermissionError ? (
            <Button
              key="signOut"
              variant="primary"
              onClick={() => keycloak.logout()}
            >
              {t("signOut")}
            </Button>
          ) : (
            <Button
              key="tryAgain"
              variant="primary"
              onClick={() => {
                location.href = location.origin + location.pathname;
              }}
            >
              {t("tryAgain")}
            </Button>
          )}
        </ModalFooter>
      </Modal>
    </Page>
  );
};
