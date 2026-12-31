import adminClient from "../utils/AdminClient.ts";
import { SERVER_URL } from "../utils/constants.ts";

// Tells realms on another host where the admin console runs (see impersonation.spec.ts).
export default async function globalSetup() {
  await adminClient.updateRealm("master", {
    attributes: { frontendUrl: SERVER_URL },
  });
  return () =>
    adminClient.updateRealm("master", { attributes: { frontendUrl: "" } });
}
