<#import "template.ftl" as layout>
<@layout.emailLayout>
    <@layout.emailHeading>${msg("edgeInvitationTitle")}</@layout.emailHeading>
    <@layout.emailParagraph><@layout.emailGreeting /></@layout.emailParagraph>
    <@layout.emailParagraph>${msg("edgeInvitationBody")}</@layout.emailParagraph>
    <@layout.emailButton link>${msg("edgeInvitationAction")}</@layout.emailButton>
    <@layout.emailMuted><@layout.emailExpiry linkExpiration /></@layout.emailMuted>
    <@layout.emailMuted>${msg("edgeEmailIgnore")}</@layout.emailMuted>
</@layout.emailLayout>
