<#macro show social>
    <div class="edge-social">
        <p class="edge-social-label">${msg("identity-provider-login-label")}</p>
        <ul class="edge-social-list">
            <#list social.providers as p>
                <li>
                    <a id="social-${p.alias}" class="edge-button edge-button--secondary" href="${p.loginUrl}" data-once-link>
                        ${p.displayName!}
                    </a>
                </li>
            </#list>
        </ul>
    </div>
</#macro>
