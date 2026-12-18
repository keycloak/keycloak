import { Spinner } from "@patternfly/react-core";
import { useTranslation } from "react-i18next";

/**
 * A spinner with a translated accessible name. It reads the translation itself, so that it follows
 * language changes even when created ahead of time, for example as a `Suspense` fallback.
 */
export const LoadingSpinner = () => {
  const { t } = useTranslation();
  return (
    <Spinner
      aria-label={t("spinnerLoading")}
      aria-valuetext={t("spinnerLoading")}
    />
  );
};
