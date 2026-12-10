import { PageSection, type PageSectionProps } from "@patternfly/react-core";
import type { PropsWithChildren, ReactNode } from "react";

type AdminPageContentProps = Pick<
  PageSectionProps,
  "children" | "className" | "hasBodyWrapper" | "padding" | "variant"
> & {
  "data-testid"?: string;
};

/** Leaves padding to the content by default so tabs and tables can use their own insets. */
export const AdminPageContent = (props: AdminPageContentProps) => (
  <PageSection padding={{ default: "noPadding" }} {...props} />
);

type AdminPageProps = PropsWithChildren<{
  header: ReactNode;
  contentProps?: Omit<AdminPageContentProps, "children">;
}>;

/** Pairs a page header with its content and adds the standard spacing below it. */
export const AdminPage = ({
  header,
  contentProps,
  children,
}: AdminPageProps) => (
  <>
    {header}
    <AdminPageContent className="pf-v6-u-pb-md" {...contentProps}>
      {children}
    </AdminPageContent>
  </>
);
