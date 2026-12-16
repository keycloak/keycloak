import { Divider, Flex, FormSection, Title } from "@patternfly/react-core";
import { Children, PropsWithChildren } from "react";

const columnLayout = {
  direction: { default: "column" },
  flexWrap: { default: "nowrap" },
  spaceItems: { default: "spaceItemsNone" },
} as const;

/** Adds spacing and a divider between adjacent form sections. */
export const FormSectionStack = ({
  children,
  className,
}: PropsWithChildren<{ className?: string }>) => (
  <Flex {...columnLayout} gap={{ default: "gapLg" }} className={className}>
    {Children.map(Children.toArray(children), (section, index) => (
      <>
        {index > 0 && <Divider aria-hidden />}
        {section}
      </>
    ))}
  </Flex>
);

/** Groups related fields under a shared heading style with consistent spacing between fields. */
export const TitledFormSection = ({
  title,
  children,
}: PropsWithChildren<{ title: string }>) => (
  <FormSection
    className="pf-v6-u-my-0"
    title={
      <Title headingLevel="h2" size="xl">
        {title}
      </Title>
    }
  >
    <Flex {...columnLayout} gap={{ default: "gapLg" }}>
      {children}
    </Flex>
  </FormSection>
);
