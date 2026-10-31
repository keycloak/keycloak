// CONFORMANCE TEST ADJUSTMENT, used only by the realms of the FAPI conformance tests of this module.
//
// It adjusts what Keycloak puts in the ID token so that the OpenID Foundation conformance suite does not finish its
// modules with warnings about claims the client did not request or that the suite does not know. This is test
// configuration, not a recommended Keycloak setup. Script mappers run after the attribute and property mappers, so
// this sees the claims they added.

// Change 1: remove the typ and sid claims.
// Reason: Keycloak always adds typ ("ID") and sid to its ID tokens, which the suite warns about.
token.type(null);
token.setSessionId(null);

// Change 2: remove the email and email_verified claims.
// Reason: they are the claims of the email scope, a default scope of the clients, which the suite does not request.
// The userinfo endpoint still returns them, e.g. when the suite requests them with the claims parameter. The email
// mappers put the claims in the other claims of the token, not in its email fields.
token.getOtherClaims().remove("email");
token.getOtherClaims().remove("email_verified");
