import {
  Grid,
  GridItem,
  GridProps,
  JumpLinks,
  JumpLinksItem,
  PageSection,
} from "@patternfly/react-core";
import { ReactNode, useEffect, useMemo, useState } from "react";
import { FormPanel } from "./FormPanel";
import { FormSectionStack } from "./FormSections";
import { ScrollPanel } from "./ScrollPanel";

export const mainPageContentId = "kc-main-content-page-container";

type ScrollSection = {
  title: string;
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

  const [activeSection, setActiveSection] = useState(0);

  useEffect(() => {
    const scroller = document.getElementById(mainPageContentId);
    if (!scroller) return;

    const offset = 100;
    const updateActive = () => {
      const scrollTop = scroller.scrollTop + offset;
      let active = 0;
      shownSections.forEach(({ title }, index) => {
        const id = spacesToHyphens(title.toLowerCase());
        const el = document.getElementById(id);
        if (el && scrollTop >= el.offsetTop) {
          active = index;
        }
      });
      setActiveSection(active);
    };

    updateActive();
    scroller.addEventListener("scroll", updateActive);
    return () => scroller.removeEventListener("scroll", updateActive);
  }, [shownSections]);

  const panels = shownSections.map(({ title, panel }) => {
    const scrollId = spacesToHyphens(title.toLowerCase());

    return borders ? (
      <FormPanel
        key={title}
        scrollId={scrollId}
        title={title}
        className="pf-v6-u-mt-lg"
      >
        {panel}
      </FormPanel>
    ) : (
      <ScrollPanel key={title} scrollId={scrollId} title={title}>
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
        <PageSection
          hasBodyWrapper={false}
          stickyOnBreakpoint={{ default: "top" }}
        >
          <JumpLinks isVertical label={label}>
            {shownSections.map(({ title }, index) => {
              const scrollId = spacesToHyphens(title.toLowerCase());

              return (
                <JumpLinksItem
                  key={title}
                  href={`#${scrollId}`}
                  isActive={activeSection === index}
                  onClick={(event) => {
                    // HashRouter treats href hashes as routes; only scroll in-page.
                    event.preventDefault();
                    const element = document.getElementById(scrollId);
                    if (element) {
                      element.scrollIntoView({
                        behavior: "smooth",
                        block: "start",
                      });
                    }
                  }}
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
