import {
  Grid,
  GridItem,
  GridProps,
  JumpLinks,
  JumpLinksItem,
  PageSection,
} from "@patternfly/react-core";
import { ReactNode, useMemo } from "react";
import { FormPanel } from "./FormPanel";
import { FormSectionStack } from "./FormSections";
import { ScrollPanel } from "./ScrollPanel";

export const mainPageContentId = "kc-main-content-page-container";

type ScrollSection = {
  title: string;
  description?: string;
  panel: ReactNode;
  isHidden?: boolean;
};

type ScrollFormProps = GridProps & {
  label: string;
  sections: ScrollSection[];
  borders?: boolean;
};

const spacesToHyphens = (string: string): string => {
  return string.replace(/\s+/g, "-");
};

export const ScrollForm = ({
  label,
  sections,
  borders = false,
  ...rest
}: ScrollFormProps) => {
  const shownSections = useMemo(
    () => sections.filter(({ isHidden }) => !isHidden),
    [sections],
  );

  const panels = shownSections.map(({ title, panel, description }) => {
    const scrollId = spacesToHyphens(title.toLowerCase());

    return borders ? (
      <FormPanel
        key={title}
        scrollId={scrollId}
        title={title}
        description={description}
        className="pf-v6-u-mt-lg"
      >
        {panel}
      </FormPanel>
    ) : (
      <ScrollPanel
        key={title}
        scrollId={scrollId}
        title={title}
        description={description}
      >
        {panel}
      </ScrollPanel>
    );
  });

  return (
    <Grid hasGutter {...rest}>
      <GridItem md={8} sm={12}>
        {borders ? (
          panels
        ) : (
          <FormSectionStack className="pf-v6-u-pt-lg">
            {panels}
          </FormSectionStack>
        )}
      </GridItem>
      <GridItem md={4} sm={12} order={{ default: "-1", md: "1" }}>
        <PageSection hasBodyWrapper={false} className="pf-m-sticky-top-base">
          <JumpLinks
            isVertical
            scrollableSelector={`#${mainPageContentId}`}
            label={label}
            offset={100}
          >
            {shownSections.map(({ title }) => {
              const scrollId = spacesToHyphens(title.toLowerCase());
              // PatternFly resolves `node` with querySelector; escape so titles
              // with CSS metacharacters (e.g. French apostrophes) still match.
              const scrollSelector = `#${CSS.escape(scrollId)}`;

              return (
                <JumpLinksItem
                  key={title}
                  href={`#${scrollId}`}
                  node={scrollSelector}
                  data-testid={`jump-link-${scrollId}`}
                >
                  {title}
                </JumpLinksItem>
              );
            })}
          </JumpLinks>
        </PageSection>
      </GridItem>
    </Grid>
  );
};
