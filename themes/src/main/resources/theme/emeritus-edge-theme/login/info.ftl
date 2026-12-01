<#import "template.ftl" as layout>
<@layout.registrationLayout displayMessage=false; section>
    <#if section = "header">
        <#if pageRedirectUri?has_content && !actionUri?has_content>
            <span class="edge-sr-only">${kcSanitize(message.summary)?no_esc}</span>
        <#elseif messageHeader??>
            ${kcSanitize(msg("${messageHeader}"))?no_esc}
        <#else>
            ${kcSanitize(message.summary)?no_esc}
        </#if>
    <#elseif section = "form">
        <#-- Action-token confirmations require explicit user approval. -->
        <#if actionUri?has_content>
            <div class="edge-instructions edge-instructions--result">
                <p>${kcSanitize(message.summary)?no_esc}</p>
            </div>
            <div class="edge-links">
                <a class="edge-button edge-button--green" href="${actionUri}">${msg("proceedWithAction")}</a>
            </div>
        <#elseif pageRedirectUri?has_content>
            <meta http-equiv="refresh" content="0;url=${pageRedirectUri}">
            <p class="edge-sr-only">${kcSanitize(message.summary)?no_esc}</p>
        <#else>
            <div class="edge-instructions edge-instructions--result">
                <p>${kcSanitize(message.summary)?no_esc}</p>
            </div>

            <div class="edge-links">
                <#if skipLink??>
                <#elseif message.type == "error" && client?? && client.clientId?has_content>
                    <#assign edgeLogoutUrl=url.loginUrl?keep_before("/login-actions/") + "/protocol/openid-connect/logout?client_id=" + client.clientId?url>
                    <a class="edge-button edge-button--green" href="${edgeLogoutUrl}">
                        ${msg("edgeSignOutAndTryAgain")}
                    </a>
                <#elseif (client.baseUrl)?has_content>
                    <a href="${client.baseUrl}">${msg("backToApplication")}</a>
                </#if>
            </div>
        </#if>
    </#if>
</@layout.registrationLayout>
