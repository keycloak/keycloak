import PolicyEvaluationResponse from "@keycloak/keycloak-admin-client/lib/defs/policyEvaluationResponse";
import { useMemo } from "react";
import { Alert, List, ListItem, Content } from "@patternfly/react-core";
import { useTranslation } from "react-i18next";
import { sortBy } from "lodash-es";

type PermissionEvaluationResultProps = {
  evaluateResult: PolicyEvaluationResponse;
};

export const PermissionEvaluationResult = ({
  evaluateResult,
}: PermissionEvaluationResultProps) => {
  const { t } = useTranslation();
  const evaluatedResult = evaluateResult.results?.[0];
  const alertTitle =
    evaluatedResult?.resource?.name ?? t("permissionEvaluationAlertTitle");
  const alertVariant =
    evaluateResult.status === "PERMIT" ? "success" : "warning";

  const evaluatedAllowedScopes = useMemo(
    () => sortBy(evaluatedResult?.allowedScopes || [], "name"),
    [evaluatedResult],
  );
  const evaluatedDeniedScopes = useMemo(
    () => sortBy(evaluatedResult?.deniedScopes || [], "name"),
    [evaluatedResult],
  );
  const evaluatedPolicies = useMemo(
    () => sortBy(evaluatedResult?.policies || [], "name"),
    [evaluatedResult],
  );

  const evaluatedPermission = function (title: string, ...decisions: string[]) {
    const permissions = evaluatedPolicies.filter((p) =>
      decisions.some(
        (decision) => decision === (p.memberScopeDecision ?? p.status),
      ),
    );

    if (permissions.length == 0) {
      return;
    }

    return (
      <>
        <Content component="p" className="pf-v6-u-pt-sm">
          <strong>{t(title)}</strong>:
        </Content>
        <List aria-label={t(title)} className="pf-v6-u-mt-sm">
          {permissions.map((p) => (
            <ListItem key={p.policy?.id}>
              {t("evaluatedPolicy", {
                name: p.policy?.name,
                status: p.memberScopeDecision
                  ? t(`memberScopeDecision.${p.memberScopeDecision}`)
                  : p.status,
              })}
            </ListItem>
          ))}
        </List>
      </>
    );
  };

  return (
    <Alert isInline variant={alertVariant} title={alertTitle} component="h6">
      {evaluatedAllowedScopes.length > 0 && (
        <>
          <Content component="p">
            <b>{t("grantedScope")}</b>
          </Content>
          <List className="pf-v6-u-mt-sm">
            {evaluatedAllowedScopes.map((scope) => (
              <ListItem key={scope.id}>{scope.name}</ListItem>
            ))}
          </List>
        </>
      )}

      {evaluatedDeniedScopes.length > 0 && (
        <>
          <Content component="p" className="pf-v6-u-pt-sm">
            <strong>{t("deniedScope")}</strong>
          </Content>

          <List className="pf-v6-u-mt-sm">
            {evaluatedDeniedScopes.map((scope) => (
              <ListItem key={scope.id}>{scope.name}</ListItem>
            ))}
          </List>
        </>
      )}

      {evaluatedPermission("grantedPermissions", "PERMIT", "GRANT")}
      {evaluatedPermission("permissionsWithoutGrant", "NO_GRANT")}
      {evaluatedPermission(
        "deniedPermissions",
        "DENY",
        "EXPLICIT_DENY",
        "INDETERMINATE",
      )}
    </Alert>
  );
};
