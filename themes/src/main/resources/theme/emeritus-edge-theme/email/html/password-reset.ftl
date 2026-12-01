<#import "template.ftl" as layout>
<@layout.emailLayout>
    <@layout.emailHeading>${msg("edgeResetTitle")}</@layout.emailHeading>
    <@layout.emailParagraph><@layout.emailGreeting /></@layout.emailParagraph>
    <@layout.emailParagraph>${msg("edgeResetBody")}</@layout.emailParagraph>
    <@layout.emailButton link>${msg("edgeResetAction")}</@layout.emailButton>
    <@layout.emailMuted><@layout.emailExpiry linkExpiration /></@layout.emailMuted>
    <@layout.emailMuted>${msg("edgeEmailIgnore")}</@layout.emailMuted>
</@layout.emailLayout>
