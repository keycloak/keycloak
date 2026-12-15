import { Card, CardBody, CardHeader, CardTitle } from "@patternfly/react-core";
import { PropsWithChildren, useId } from "react";
import { FormSectionHeading } from "./FormSections";
import { FormTitle } from "./FormTitle";

type FormPanelProps = {
  title: string;
  description?: string;
  scrollId?: string;
  className?: string;
};

export const FormPanel = ({
  title,
  description,
  children,
  scrollId,
  className,
}: PropsWithChildren<FormPanelProps>) => {
  const id = useId();
  const heading = (
    <CardTitle tabIndex={0}>
      <FormTitle
        id={scrollId}
        title={title}
        {...(description ? { className: "pf-v6-u-mb-0" } : {})}
      />
    </CardTitle>
  );

  return (
    <Card id={id} className={className} isPlain>
      <CardHeader className="kc-form-panel__header">
        {description ? (
          <FormSectionHeading description={description}>
            {heading}
          </FormSectionHeading>
        ) : (
          heading
        )}
      </CardHeader>
      <CardBody className="kc-form-panel__body">{children}</CardBody>
    </Card>
  );
};
