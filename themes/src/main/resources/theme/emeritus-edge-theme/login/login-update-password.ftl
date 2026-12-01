<#import "template.ftl" as layout>
<@layout.registrationLayout
    displayMessage=!messagesPerField.existsError('password-new', 'password-confirm')
    displayInfo=false;
    section
>
    <#if section = "header">
        ${msg("updatePasswordTitle")}
    <#elseif section = "form">
        <form id="kc-passwd-update-form" class="edge-form" action="${url.loginAction}" method="post">
            <div class="edge-instructions">
                <#if username?? && username?has_content>
                    <p>${msg("edgePasswordInstruction")} <strong>${username}</strong></p>
                <#elseif user?? && user.email?? && user.email?has_content>
                    <p>${msg("edgePasswordInstruction")} <strong>${user.email}</strong></p>
                <#elseif user?? && user.username?? && user.username?has_content>
                    <p>${msg("edgePasswordInstruction")} <strong>${user.username}</strong></p>
                <#elseif auth?? && auth.user?? && auth.user.email?? && auth.user.email?has_content>
                    <p>${msg("edgePasswordInstruction")} <strong>${auth.user.email}</strong></p>
                <#elseif auth?? && auth.username?? && auth.username?has_content>
                    <p>${msg("edgePasswordInstruction")} <strong>${auth.username}</strong></p>
                <#else>
                    <p>${msg("edgePasswordInstruction")}</p>
                </#if>
            </div>

            <div class="edge-field <#if messagesPerField.existsError('password-new')>edge-field--error</#if>">
                <label for="password-new">${msg("passwordNew")}</label>
                <input
                    id="password-new"
                    name="password-new"
                    type="password"
                    autocomplete="new-password"
                    autofocus
                    aria-invalid="<#if messagesPerField.existsError('password-new')>true<#else>false</#if>"
                    <#if messagesPerField.existsError('password-new')>aria-describedby="input-error-password-new"</#if>
                >
                <#if messagesPerField.existsError('password-new')>
                    <p id="input-error-password-new" class="edge-error-text" aria-live="polite">
                        ${kcSanitize(messagesPerField.get('password-new'))?no_esc}
                    </p>
                </#if>
            </div>

            <div class="edge-field <#if messagesPerField.existsError('password-confirm')>edge-field--error</#if>">
                <label for="password-confirm">${msg("passwordConfirm")}</label>
                <input
                    id="password-confirm"
                    name="password-confirm"
                    type="password"
                    autocomplete="new-password"
                    aria-invalid="<#if messagesPerField.existsError('password-confirm')>true<#else>false</#if>"
                    <#if messagesPerField.existsError('password-confirm')>aria-describedby="input-error-password-confirm"</#if>
                >
                <#if messagesPerField.existsError('password-confirm')>
                    <p id="input-error-password-confirm" class="edge-error-text" aria-live="polite">
                        ${kcSanitize(messagesPerField.get('password-confirm'))?no_esc}
                    </p>
                </#if>
            </div>

            <div class="edge-form-actions">
                <#if isAppInitiatedAction?? && isAppInitiatedAction>
                    <button id="cancel-aia" name="cancel-aia" value="true" class="edge-button edge-button--secondary" type="submit">
                        ${msg("doCancel")}
                    </button>
                </#if>
                <button id="kc-passwd-update" class="edge-button edge-button--green" type="submit">
                    ${msg("edgeSavePassword")}
                </button>
            </div>
        </form>
    </#if>
</@layout.registrationLayout>
