import {
  CardTitle,
  Content,
  Divider,
  Flex,
  Gallery,
  Title,
} from "@patternfly/react-core";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { ClickableCard } from "./ClickableCard";

type ProviderOption = {
  id: string;
  name: string;
  icon: ReactNode;
};

type ProviderPickerProps = {
  groups: { title: string; providers: ProviderOption[] }[];
  onSelect: (providerId: string) => void;
};

/** Shares the grouped card layout between the identity provider and user federation pickers. */
export const ProviderPicker = ({ groups, onSelect }: ProviderPickerProps) => {
  const { t } = useTranslation();

  return (
    <div className="pf-v6-u-pb-md">
      <Content component="p" className="pf-v6-u-py-sm pf-v6-u-mb-md">
        {t("getStarted")}
      </Content>
      {groups.map(({ title, providers }, index) => (
        <section
          key={title}
          className={index > 0 ? "pf-v6-u-mt-lg" : undefined}
        >
          <Title headingLevel="h2" size="xl">
            {title}
          </Title>
          <Divider className="pf-v6-u-mb-md" />
          <Gallery hasGutter minWidths={{ default: "min(100%, 12.5rem)" }}>
            {providers.map(({ id, name, icon }) => (
              <ClickableCard
                key={id}
                className="pf-v6-u-justify-content-center"
                data-testid={`${id}-card`}
                onClick={() => onSelect(id)}
              >
                <CardTitle>
                  <Flex
                    direction={{ default: "column" }}
                    alignItems={{ default: "alignItemsCenter" }}
                    gap={{ default: "gapSm" }}
                    className="pf-v6-u-text-align-center"
                  >
                    <span
                      aria-hidden="true"
                      className="pf-v6-u-display-flex pf-v6-u-font-size-3xl"
                    >
                      {icon}
                    </span>
                    <span className="pf-v6-u-font-size-sm">{name}</span>
                  </Flex>
                </CardTitle>
              </ClickableCard>
            ))}
          </Gallery>
        </section>
      ))}
    </div>
  );
};
