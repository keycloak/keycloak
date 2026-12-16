/* eslint-disable react/jsx-no-useless-fragment */
// See: https://github.com/i18next/react-i18next/issues/1543
import { HTMLProps } from "react";
import { FormTitle } from "./FormTitle";
import { TitledFormSection } from "./FormSections";

type ScrollPanelProps = HTMLProps<HTMLFormElement> & {
  title: string;
  scrollId: string;
  description?: string;
};

export const ScrollPanel = (props: ScrollPanelProps) => {
  const { title, children, scrollId, description, ...rest } = props;
  if (description) {
    return (
      <TitledFormSection
        title={title}
        titleId={scrollId}
        description={description}
      >
        {children}
      </TitledFormSection>
    );
  }

  return (
    <section {...rest}>
      <>
        <FormTitle id={scrollId} title={title} headingLevel="h2" />
        {children}
      </>
    </section>
  );
};
