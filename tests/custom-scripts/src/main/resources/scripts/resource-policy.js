var resource = $evaluation.getPermission().getResource();
if (resource === null) {
    $evaluation.getAuthorizationProvider().getKeycloakSession().setAttribute("test.resource-policy.missing-resource", true);
} else if (resource.getName() === $evaluation.getContext().getIdentity().getId()) {
    $evaluation.grant();
}
