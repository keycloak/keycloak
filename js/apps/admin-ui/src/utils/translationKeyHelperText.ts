import { label } from "@keycloak/keycloak-ui-shared";
import { TFunction } from "i18next";

const TRANSLATION_KEY = /^\$\{[^}]+\}$/;

// Built-in roles and clients store their name and description as a key such
// as ${role_offline-access}. List views show the translated text; detail forms
// edit the key itself, so they say what the key resolves to.
export const translationKeyHelperText = (
  t: TFunction,
  value: unknown,
): string | undefined =>
  typeof value === "string" && TRANSLATION_KEY.test(value)
    ? t("translationKeyHelperText", { value: label(t, value) })
    : undefined;
