<#import "template.ftl" as layout>
<@layout.registrationLayout
    displayMessage=!messagesPerField.existsError('username', 'password')
    displayInfo=false
    displayRequiredFields=false;
    section
>
    <#if section = "header">
        ${msg("doLogIn")}
    <#elseif section = "form">
        <form id="kc-form-login" class="edge-form" action="${url.loginAction}" method="post" onsubmit="login.disabled=true; return true;">
            <#if !usernameHidden??>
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
            </#if>

            <div class="edge-field <#if messagesPerField.existsError('password')>edge-field--error</#if>">
                <label for="password">${msg("password")}</label>
                <input
                    id="password"
                    name="password"
                    type="password"
                    autocomplete="current-password"
                    aria-invalid="<#if messagesPerField.existsError('password')>true<#else>false</#if>"
                    <#if messagesPerField.existsError('password')>aria-describedby="input-error-password"</#if>
                >
                <#if messagesPerField.existsError('password')>
                    <p id="input-error-password" class="edge-error-text" aria-live="polite">
                        ${kcSanitize(messagesPerField.get('password'))?no_esc}
                    </p>
                </#if>
            </div>

            <div class="edge-login-options">
                <#if realm.rememberMe && !usernameEditDisabled??>
                    <label class="edge-checkbox" for="rememberMe">
                        <input
                            id="rememberMe"
                            name="rememberMe"
                            type="checkbox"
                            <#if login.rememberMe??>checked</#if>
                        >
                        <span>${msg("rememberMe")}</span>
                    </label>
                </#if>

                <#if realm.resetPasswordAllowed>
                    <a href="${url.loginResetCredentialsUrl}" class="edge-login-link">${msg("doForgotPassword")}</a>
                </#if>
            </div>

            <button id="kc-login" name="login" type="submit" class="edge-button edge-button--green">
                ${msg("doLogIn")}
            </button>
        </form>
    <#elseif section = "socialProviders">
        <#if realm.password && social.providers?? && social.providers?has_content>
            <#import "social-providers.ftl" as identityProviders>
            <@identityProviders.show social=social />
        </#if>
    </#if>
</@layout.registrationLayout>
