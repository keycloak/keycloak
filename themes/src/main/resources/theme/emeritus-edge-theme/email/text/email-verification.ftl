<#import "template.ftl" as layout>
<@layout.emailLayout>
${msg("edgeVerificationTitle")}

<@layout.emailGreeting />

${msg("edgeVerificationBody")}

<@layout.emailButton link>${msg("edgeVerificationAction")}</@layout.emailButton>

<@layout.emailMuted><@layout.emailExpiry linkExpiration /></@layout.emailMuted>
<@layout.emailMuted>${msg("edgeEmailIgnore")}</@layout.emailMuted>
</@layout.emailLayout>
