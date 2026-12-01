<#ftl output_format="plainText">
<#-- Plain-text equivalents of the shared Emeritus Edge email components. -->
<#macro emailLayout>
<#nested>

${msg("edgeEmailFooter")}
</#macro>

<#macro emailHeading><#nested>
</#macro>
<#macro emailParagraph><#nested>
</#macro>
<#macro emailButton href>[<#nested>] ${href}
</#macro>
<#macro emailMuted><#nested>
</#macro>

<#macro emailGreeting>
    <#if user?? && user.firstName?? && user.firstName?has_content>
        <#assign edgeRecipientName=user.firstName>
        <#if user.lastName?? && user.lastName?has_content>
            <#assign edgeRecipientName=edgeRecipientName + " " + user.lastName>
        </#if>
        ${msg("edgeEmailGreeting", edgeRecipientName)}
    <#elseif user?? && user.username?? && user.username?has_content>
        ${msg("edgeEmailGreeting", user.username)}
    <#else>
        ${msg("edgeEmailGreetingFallback")}
    </#if>
</#macro>

<#macro emailExpiry expiration>
${msg("edgeEmailExpiry", linkExpirationFormatter(expiration))}
</#macro>
