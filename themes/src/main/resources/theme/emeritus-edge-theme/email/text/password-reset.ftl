<#import "template.ftl" as layout>
<@layout.emailLayout>
${msg("edgeResetTitle")}

<@layout.emailGreeting />

${msg("edgeResetBody")}

<@layout.emailButton link>${msg("edgeResetAction")}</@layout.emailButton>

<@layout.emailMuted><@layout.emailExpiry linkExpiration /></@layout.emailMuted>
<@layout.emailMuted>${msg("edgeEmailIgnore")}</@layout.emailMuted>
</@layout.emailLayout>
