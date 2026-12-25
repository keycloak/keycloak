import type UserRepresentation from "@keycloak/keycloak-admin-client/lib/defs/userRepresentation";
import { Tooltip } from "@patternfly/react-core";
import { ExclamationCircleIcon } from "@patternfly/react-icons";
import { JSX } from "react";
import { useTranslation } from "react-i18next";
import "../../user/user-section.css";
import { emptyFormatter } from "../../util";

export const ValidatedEmail = (user: UserRepresentation) => {
  const { t } = useTranslation();
  return (
    <>
      {!user.emailVerified && (
        <Tooltip content={t("notVerified")}>
          <ExclamationCircleIcon className="keycloak__user-section__email-verified" />
        </Tooltip>
      )}{" "}
      {emptyFormatter()(user.email) as JSX.Element}
    </>
  );
};
