<#import "template.ftl" as layout>
<@layout.emailLayout>
${msg("edgeInvitationTitle")}

<@layout.emailGreeting />

${msg("edgeInvitationBody")}

<@layout.emailButton link>${msg("edgeInvitationAction")}</@layout.emailButton>

<@layout.emailMuted><@layout.emailExpiry linkExpiration /></@layout.emailMuted>
<@layout.emailMuted>${msg("edgeEmailIgnore")}</@layout.emailMuted>
</@layout.emailLayout>
