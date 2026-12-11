import {
  getNetworkErrorMessage,
  getNetworkErrorDescription,
} from "@keycloak/keycloak-ui-shared";
import { CONTENT_TYPE_HEADER, CONTENT_TYPE_JSON } from "./constants";

export class ApiError extends Error {
  description?: string;
  status: number;

  constructor(message: string, status: number, description?: string) {
    super(message);
    this.status = status;
    this.description = description;
  }
}

export async function parseResponse<T>(response: Response): Promise<T> {
  const contentType = response.headers.get(CONTENT_TYPE_HEADER);
  const isJSON = contentType ? contentType.includes(CONTENT_TYPE_JSON) : false;

  if (!isJSON) {
    throw new ApiError(
      `Expected response to have a JSON content type, got '${contentType}' instead.`,
      response.status,
    );
  }

  const data = await parseJSON(response);

  if (!response.ok) {
    const message = getNetworkErrorMessage(data);
    const description = getNetworkErrorDescription(data);

    if (!message) {
      throw new ApiError(
        "Unable to retrieve error message from response, no matching key found.",
        response.status,
      );
    }

    throw new ApiError(message, response.status, description);
  }

  return data as T;
}

async function parseJSON(response: Response): Promise<unknown> {
  try {
    return await response.json();
  } catch (error) {
    if (error instanceof Error && error.name === "AbortError") {
      throw error;
    }

    if (!response.ok) {
      throw new ApiError(
        "Unable to parse response as valid JSON.",
        response.status,
      );
    }

    throw new Error("Unable to parse response as valid JSON.", {
      cause: error,
    });
  }
}
