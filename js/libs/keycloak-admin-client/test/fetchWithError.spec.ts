import { expect } from "chai";
import { NetworkError, fetchWithError } from "../src/utils/fetchWithError.js";

function respond(status: number, body: unknown, contentType: string) {
  const fetchImpl = () =>
    Promise.resolve(
      new Response(JSON.stringify(body), {
        status,
        headers: { "Content-Type": contentType },
      }),
    );
  return fetchWithError("http://localhost/test", undefined, fetchImpl);
}

async function failure(promise: Promise<Response>) {
  try {
    await promise;
  } catch (error) {
    expect(error).to.be.instanceOf(NetworkError);
    return error as NetworkError;
  }
  throw new Error("expected the request to fail");
}

describe("fetchWithError", () => {
  void it("uses the error of an OAuth2 error response", async () => {
    const error = await failure(
      respond(
        400,
        { error: "invalid_request", error_description: "bad" },
        "application/json",
      ),
    );

    expect(error.message).to.equal("invalid_request");
  });

  void it("uses the detail of a problem details response", async () => {
    const problem = {
      type: "urn:keycloak:admin-api:v2:problem:not-found",
      title: "Not found",
      status: 404,
      detail: "Cannot find the specified client",
    };
    const error = await failure(
      respond(404, problem, "application/problem+json"),
    );

    expect(error.message).to.equal("Cannot find the specified client");
    expect(error.responseData).to.deep.equal(problem);
  });

  void it("falls back to the title of a problem without a detail", async () => {
    const error = await failure(
      respond(
        401,
        {
          type: "urn:keycloak:admin-api:v2:problem:unauthenticated",
          title: "Authentication required",
          status: 401,
        },
        "application/problem+json",
      ),
    );

    expect(error.message).to.equal("Authentication required");
  });

  void it("lists the violations of a validation problem", async () => {
    const error = await failure(
      respond(
        400,
        {
          type: "urn:keycloak:admin-api:v2:problem:validation-failed",
          title: "Validation failed",
          status: 400,
          detail: "Provided data is invalid",
          violations: [
            { field: "clientId", message: "must not be blank" },
            { message: "request is invalid" },
          ],
        },
        "application/problem+json",
      ),
    );

    expect(error.message).to.equal(
      "Provided data is invalid\nclientId: must not be blank\nrequest is invalid",
    );
  });
});
