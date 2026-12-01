<#import "template.ftl" as layout>
<@layout.emailLayout>
    <@layout.emailHeading>${msg("edgeVerificationTitle")}</@layout.emailHeading>
    <@layout.emailParagraph><@layout.emailGreeting /></@layout.emailParagraph>
    <@layout.emailParagraph>${msg("edgeVerificationBody")}</@layout.emailParagraph>
    <@layout.emailButton link>${msg("edgeVerificationAction")}</@layout.emailButton>
    <@layout.emailMuted><@layout.emailExpiry linkExpiration /></@layout.emailMuted>
    <@layout.emailMuted>${msg("edgeEmailIgnore")}</@layout.emailMuted>
</@layout.emailLayout>
