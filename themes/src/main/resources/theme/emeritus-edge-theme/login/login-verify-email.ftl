<#import "template.ftl" as layout>
<@layout.registrationLayout displayInfo=true; section>
    <#if section = "header">
        ${msg("emailVerifyTitle")}
    <#elseif section = "form">
        <div class="edge-instructions">
            <#if verifyEmail??>
                <p>${msg("emailVerifyInstruction1", verifyEmail)}</p>
            <#else>
                <p>${msg("emailVerifyInstruction4", user.email)}</p>
            </#if>
        </div>

        <#if isAppInitiatedAction??>
            <form id="kc-verify-email-form" class="edge-form" action="${url.loginAction}" method="post">
                <div class="edge-form-actions">
                    <button class="edge-button edge-button--secondary" type="submit" name="cancel-aia" value="true" formnovalidate>
                        ${msg("doCancel")}
                    </button>
                    <#if verifyEmail??>
                        <button id="kc-verify-email" class="edge-button edge-button--green" type="submit">
                            ${msg("emailVerifyResend")}
                        </button>
                    <#else>
                        <button id="kc-verify-email" class="edge-button edge-button--green" type="submit">
                            ${msg("emailVerifySend")}
                        </button>
                    </#if>
                </div>
            </form>
        </#if>
    <#elseif section = "info">
        <#if !isAppInitiatedAction??>
            <p>
                ${msg("emailVerifyInstruction2")}
                <a href="${url.loginAction}">${msg("doClickHere")}</a>
                ${msg("emailVerifyInstruction3")}
            </p>
        </#if>
    </#if>
</@layout.registrationLayout>
