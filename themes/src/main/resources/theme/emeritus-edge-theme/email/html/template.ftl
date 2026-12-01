<#-- Shared HTML layout and components for Emeritus Edge email templates. -->
<#macro emailLayout>
<!DOCTYPE html>
<html lang="en">
<head>
    <meta charset="UTF-8">
    <meta name="viewport" content="width=device-width, initial-scale=1.0">
    <title>Emeritus Edge</title>
    <style>
        body { margin: 0; padding: 0; background: #F4F6F8; color: #0A2837; font-family: Arial, Helvetica, sans-serif; }
        table { border-collapse: collapse; }
        a { color: #007A47; }
        .edge-email-shell { width: 100%; background: #F4F6F8; }
        .edge-email-card { width: 100%; max-width: 600px; background: #FFFFFF; border: 1px solid #E3E8EC; }
        .edge-email-header { padding: 28px 36px; background: #0A2837; }
        .edge-email-brand { color: #FFFFFF; font-size: 18px; font-weight: 700; letter-spacing: -0.01em; }
        .edge-email-accent { display: inline-block; width: 5px; height: 20px; margin-left: 8px; vertical-align: -3px; border-radius: 2px; background: #00BE6D; }
        .edge-email-body { padding: 40px 36px; }
        .edge-email-heading { margin: 0 0 18px; color: #0A2837; font-size: 26px; line-height: 1.2; }
        .edge-email-paragraph { margin: 0 0 18px; color: #4A5A64; font-size: 15px; line-height: 1.6; }
        .edge-email-muted { margin: 24px 0 0; color: #5B6B75; font-size: 12px; line-height: 1.5; }
        .edge-email-button { display: inline-block; padding: 14px 22px; border-radius: 8px; background: #00BE6D; color: #062014 !important; font-size: 15px; font-weight: 700; text-decoration: none; }
        .edge-email-footer { padding: 20px 36px; border-top: 1px solid #E3E8EC; color: #5B6B75; font-size: 12px; line-height: 1.5; }
        @media only screen and (max-width: 640px) {
            .edge-email-header, .edge-email-body, .edge-email-footer { padding-left: 22px !important; padding-right: 22px !important; }
        }
    </style>
</head>
<body>
    <table role="presentation" class="edge-email-shell" width="100%">
        <tr>
            <td align="center" style="padding: 32px 16px;">
                <table role="presentation" class="edge-email-card" width="100%">
                    <tr>
                        <td class="edge-email-header">
                            <span class="edge-email-brand">Emeritus Edge</span><span class="edge-email-accent" aria-hidden="true"></span>
                        </td>
                    </tr>
                    <tr>
                        <td class="edge-email-body">
                            <#nested>
                        </td>
                    </tr>
                    <tr>
                        <td class="edge-email-footer">${msg("edgeEmailFooter")}</td>
                    </tr>
                </table>
            </td>
        </tr>
    </table>
</body>
</html>
</#macro>

<#macro emailHeading><h1 class="edge-email-heading"><#nested></h1></#macro>
<#macro emailParagraph><p class="edge-email-paragraph"><#nested></p></#macro>
<#macro emailButton href><p style="margin: 28px 0 0;"><a class="edge-email-button" href="${href}"><#nested></a></p></#macro>
<#macro emailMuted><p class="edge-email-muted"><#nested></p></#macro>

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
