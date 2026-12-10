import { Skeleton } from "@patternfly/react-core";
import { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import style from "./loading-overlay.module.css";

type LoadingOverlayProps = {
  isLoading: boolean;
  children: ReactNode;
  className?: string;
  skeleton?: ReactNode;
  "data-testid"?: string;
};

export const TableLoadingSkeleton = ({ rows = 5 }: { rows?: number }) => {
  const { t } = useTranslation();

  return (
    <>
      <span className="pf-v5-screen-reader">{t("spinnerLoading")}</span>
      {Array.from({ length: rows }).map((_, rowIndex) => (
        <div className={style.skeletonRow} key={rowIndex}>
          <Skeleton className={style.skeletonCellWide} height="2rem" />
          <Skeleton className={style.skeletonCell} height="2rem" />
          <Skeleton className={style.skeletonCell} height="2rem" />
        </div>
      ))}
    </>
  );
};

export const LoadingOverlay = ({
  isLoading,
  children,
  className,
  skeleton,
  "data-testid": dataTestId,
}: LoadingOverlayProps) => {
  return (
    <div
      className={`${style.overlay} ${isLoading ? style.overlayBusy : ""} ${className ?? ""}`}
      aria-busy={isLoading}
      data-testid={dataTestId}
    >
      <div
        className={style.overlayContent}
        // React 18 drops boolean values for unrecognized attributes; an empty
        // string is required for the browser to honor the inert attribute.
        {...(isLoading ? ({ inert: "" } as Record<string, string>) : {})}
      >
        {children}
      </div>
      {isLoading && (
        <div
          className={style.overlaySkeleton}
          data-testid="table-loading-overlay"
        >
          {skeleton ?? <TableLoadingSkeleton />}
        </div>
      )}
    </div>
  );
};
