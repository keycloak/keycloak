import {
  Content,
  Divider,
  Flex,
  FormSection,
  Title,
} from "@patternfly/react-core";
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

export const FormSectionHeading = ({
  children,
  description,
}: PropsWithChildren<{ description: string }>) => (
  <Flex {...columnLayout} gap={{ default: "gapSm" }} className="pf-v6-u-mb-md">
    {children}
    <Content component="p">{description}</Content>
  </Flex>
);

/** Groups related fields under a shared heading style with consistent spacing between fields. */
export const TitledFormSection = ({
  title,
  titleId,
  description,
  children,
}: PropsWithChildren<{
  title: string;
  titleId?: string;
  description?: string;
}>) => {
  const heading = (
    <Title
      id={titleId}
      headingLevel="h2"
      size="xl"
      tabIndex={titleId ? 0 : undefined}
    >
      {title}
    </Title>
  );

  return (
    <FormSection
      className="pf-v6-u-my-0"
      {...(titleId ? { "aria-labelledby": titleId } : {})}
      title={
        description ? (
          <FormSectionHeading description={description}>
            {heading}
          </FormSectionHeading>
        ) : (
          heading
        )
      }
    >
      <Flex {...columnLayout} gap={{ default: "gapLg" }}>
        {children}
      </Flex>
    </FormSection>
  );
};
