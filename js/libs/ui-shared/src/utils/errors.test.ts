import { NetworkError } from "@keycloak/keycloak-admin-client";
import { describe, expect, it } from "vitest";
import { getErrorMessage, getNetworkErrorMessage } from "./errors";

const problem = {
  type: "urn:keycloak:admin-api:v2:problem:not-found",
  title: "Not found",
  status: 404,
  detail: "Cannot find the specified client",
};

describe("getNetworkErrorMessage", () => {
  it("uses the error of an OAuth2 error response", () => {
    expect(getNetworkErrorMessage({ error: "invalid_request" })).toBe(
      "invalid_request",
    );
  });

  it("uses the detail of a problem details response", () => {
    expect(getNetworkErrorMessage(problem)).toBe(
      "Cannot find the specified client",
    );
  });

  it("falls back to the title of a problem without a detail", () => {
    expect(getNetworkErrorMessage({ ...problem, detail: undefined })).toBe(
      "Not found",
    );
  });

  it("appends the violations of a problem details response", () => {
    expect(
      getNetworkErrorMessage({
        ...problem,
        detail: "Validation failed",
        violations: [
          { field: "clientId", message: "must not be blank" },
          { message: "is invalid" },
        ],
      }),
    ).toBe("Validation failed: clientId must not be blank; is invalid");
  });
});

describe("getErrorMessage", () => {
  it("uses the problem details of a NetworkError", () => {
    const error = new NetworkError("Cannot find the specified client", {
      response: new Response(null, { status: 404 }),
      responseData: problem,
    });

    expect(getErrorMessage(error)).toBe("Cannot find the specified client");
  });
});
