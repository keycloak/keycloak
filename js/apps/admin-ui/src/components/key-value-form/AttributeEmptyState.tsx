import { ListEmptyState } from "@keycloak/keycloak-ui-shared";
import { Button } from "@patternfly/react-core";
import { PlusCircleIcon } from "@patternfly/react-icons";
import { useTranslation } from "react-i18next";

type AttributeEmptyStateProps = {
  name: string;
  label: string;
  onAdd: () => void;
  isDisabled?: boolean;
  isCompact?: boolean;
};

export const AttributeEmptyState = ({
  name,
  label,
  onAdd,
  isDisabled,
  isCompact = false,
}: AttributeEmptyStateProps) => {
  const { t } = useTranslation();

  return (
    <ListEmptyState
      message={t("noAttributes", { defaultValue: t("attributes") })}
      instructions={t("missingAttributes", { label })}
      isCompact={isCompact}
    >
      <Button
        data-testid={`${name}-add-row`}
        variant={isCompact ? "link" : "primary"}
        icon={isCompact ? <PlusCircleIcon /> : undefined}
        size={isCompact ? "sm" : undefined}
        onClick={onAdd}
        isDisabled={isDisabled}
      >
        {t("addAttribute", { label })}
      </Button>
    </ListEmptyState>
  );
};
