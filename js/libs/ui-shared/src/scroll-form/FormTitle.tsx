import { Title, TitleProps } from "@patternfly/react-core";

type FormTitleProps = Omit<TitleProps, "headingLevel"> & {
  id?: string;
  title: string;
  headingLevel?: "h1" | "h2" | "h3" | "h4" | "h5" | "h6";
};

export const FormTitle = ({
  id,
  title,
  headingLevel = "h1",
  size = "xl",
  ...rest
}: FormTitleProps) => (
  <Title
    headingLevel={headingLevel}
    size={size}
    className="pf-v6-u-mb-lg"
    id={id}
    tabIndex={0} // so that jumpLink sends focus to the section for a11y
    {...rest}
  >
    {title}
  </Title>
);
