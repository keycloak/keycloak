<#--
  Recovery page for ending an existing Keycloak SSO session. This is used from
  error pages when someone tries to sign in as a different user in the same
  browser session.
-->
<#import "template.ftl" as layout>
<@layout.registrationLayout displayMessage=false; section>
    <#if section = "header">
        ${msg("edgeSignOutTitle")}
    <#elseif section = "form">
        <div class="edge-instructions edge-instructions--result">
            <p>${msg("edgeSignOutDescription")}</p>
        </div>

        <form
            id="kc-logout-confirm"
            class="edge-form"
            action="${url.logoutConfirmAction}"
            method="post"
            onsubmit="confirmLogout.disabled = true; return true;"
        >
            <input type="hidden" name="session_code" value="${logoutConfirm.code}">
            <button id="kc-logout" name="confirmLogout" class="edge-button edge-button--green" type="submit">
                ${msg("edgeSignOut")}
            </button>
        </form>

        <#if !logoutConfirm.skipLink && (client.baseUrl)?has_content>
            <div class="edge-links">
                <a href="${client.baseUrl}">${msg("backToApplication")}</a>
            </div>
        </#if>
    </#if>
</@layout.registrationLayout>
