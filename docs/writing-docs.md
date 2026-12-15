# FreeMarker

Guides use post-processing with FreeMarker to support connecting to the Java codebase. For example all configuration property guides are generated from Java code.

# Links

Links between guides should use the `@<links>` macro. For example:

* Link to guide category: `<@links.securingapps/>`
* Link to a guide in a category: `<@links.securingapps id="identity-brokering"/>`
* Link to an anchor within a guide: `<@links.authorizationservices id="services" anchor="authz-protection-api" title="Protection API"/>`

When linking to an anchor make sure there is an explicit anchor in front of the title in the target guide. See for example `[[authz-protection-api]]` in `docs/guides/authorization-services/services.adoc`

Links from a guide to legacy documentation should use two attributes in `docs/guides/attributes.adoc`. For example:

`link:{adminguide_clientpolicies_link}[{adminguide_clientpolicies_name}]`

Links from legacy documentation to a guide should use two attributes in `docs/documentation/topics/templates/document-attributes.adoc`. For example:

`link:{developerguide_jsproviders_link}[{developerguide_jsproviders_name}]`

If the link text differs from the guide or anchor title add the link title directly without the `_name` attribute.

# Escaping

If a code example includes `${`, which should not be interpreted by FreeMarker as a variable wrap the code example in the `<#noparse>` directive. For example `<#noparse><div class="${className"}></div></#noparse>`.

If a code example includes `{` which should not be interpreted by AsciiDoc as a variable wrap the code example with `++`. For example
`https://localhost:8080/realms/++{realm_name}++`.
