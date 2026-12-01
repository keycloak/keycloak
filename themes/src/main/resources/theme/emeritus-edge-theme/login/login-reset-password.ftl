<#import "template.ftl" as layout>
<@layout.registrationLayout
    displayMessage=!messagesPerField.existsError('username')
    displayInfo=false;
    section
>
    <#if section = "header">
        ${msg("emailForgotTitle")}
    <#elseif section = "form">
        <div class="edge-instructions">
            <p>${msg("emailInstruction")}</p>
        </div>

        <form id="kc-reset-password-form" class="edge-form" action="${url.loginAction}" method="post">
            <div class="edge-field <#if messagesPerField.existsError('username')>edge-field--error</#if>">
                <label for="username">${msg("usernameOrEmail")}</label>
                <input
                    id="username"
                    name="username"
                    value="${(login.username!'')}"
                    type="text"
                    autocomplete="username"
                    autofocus
                    aria-invalid="<#if messagesPerField.existsError('username')>true<#else>false</#if>"
                    <#if messagesPerField.existsError('username')>aria-describedby="input-error-username"</#if>
                >
                <#if messagesPerField.existsError('username')>
                    <p id="input-error-username" class="edge-error-text" aria-live="polite">
                        ${kcSanitize(messagesPerField.get('username'))?no_esc}
                    </p>
                </#if>
            </div>

            <button id="kc-reset-password" class="edge-button edge-button--green" type="submit">
                ${msg("doSubmit")}
            </button>
        </form>

        <div class="edge-links">
            <a href="${url.loginUrl}">${msg("backToLogin")}</a>
        </div>
    </#if>
</@layout.registrationLayout>
