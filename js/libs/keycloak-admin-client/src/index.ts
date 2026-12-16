import { KeycloakAdminClient } from "./client.js";
import { RequiredActionAlias } from "./defs/requiredActionProviderRepresentation.js";

export const requiredAction = RequiredActionAlias;
export default KeycloakAdminClient;
export {
  NetworkError,
  asDpopAwareFetch,
  fetchWithError,
} from "./utils/fetchWithError.js";
export type {
  DpopAwareFetch,
  FetchLike,
  NetworkErrorOptions,
} from "./utils/fetchWithError.js";

export type { default as OrganizationInvitationRepresentation } from "./defs/organizationInvitationRepresentation.js";
export { OrganizationInvitationStatus } from "./defs/organizationInvitationRepresentation.js";

export { Groups } from "./resources/groups.js";
export { Ssf } from "./resources/ssf.js";
export type {
  SsfAdminSubjectRequest,
  SsfAdminSubjectResponse,
  SsfClientStreamRepresentation,
  SsfConfigRepresentation,
  SsfDeleteEventsResponse,
  SsfEmitEventRequest,
  SsfEmitEventResponse,
  SsfEventRepresentation,
  SsfEventStatsRepresentation,
  SsfStreamConfigInputRepresentation,
  SsfStreamDeliveryConfig,
  SsfStreamStatusRepresentation,
} from "./defs/ssfRepresentation.js";
// V2 API types (Kiota-generated)
export type {
  OIDCClientRepresentation,
  SAMLClientRepresentation,
  ClientRepresentationV2,
} from "./resources/clientsV2.js";
