import { useRef } from "react";
import type { FieldValues, UseFormReturn } from "react-hook-form";
import { type AttributeValues, beerify, pickChangedAttributes } from "../util";

/**
 * Finds the attributes that the user changed in a form of the realm settings.
 *
 * It keeps the last attribute values that were loaded into the form or saved from it, and compares the
 * form with these. The `dirtyFields` of the form are not enough, because a change in a field array marks
 * untouched fields as dirty, and fields stay dirty after a save.
 */
export function useChangedAttributes<T extends FieldValues>({
  getValues,
  formState: { dirtyFields },
}: UseFormReturn<T>) {
  const baseline = useRef<AttributeValues>({});

  const formAttributes = () =>
    ((getValues() as FieldValues).attributes ?? {}) as AttributeValues;

  const updateBaseline = (attributes: AttributeValues = {}) => {
    baseline.current = { ...baseline.current, ...structuredClone(attributes) };
  };

  return {
    /** Call it when the form is mounted and filled, so that it includes the defaults of the fields. */
    initBaseline: () => updateBaseline(formAttributes()),
    /** Call it when the attributes of the realm are loaded into a form that can have unsaved changes. */
    updateLoaded: (loadedAttributes: AttributeValues = {}) => {
      const loadedKeys = Object.keys(loadedAttributes).map((k) => beerify(k));
      updateBaseline(
        Object.fromEntries(
          Object.entries(formAttributes()).filter(([key]) =>
            loadedKeys.includes(key),
          ),
        ),
      );
    },
    /** Call it with the changed attributes after they are saved. */
    updateSaved: updateBaseline,
    /** Returns a copy of the changed attributes, with the names and values that the form uses. */
    getChanged: (attributes?: AttributeValues) =>
      structuredClone(
        pickChangedAttributes(
          attributes,
          baseline.current,
          (dirtyFields as FieldValues).attributes,
        ),
      ),
  };
}
