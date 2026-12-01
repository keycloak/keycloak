<#import "template.ftl" as layout>
<@layout.emailLayout>
    <@layout.emailHeading>${msg("edgePasswordChangedTitle")}</@layout.emailHeading>
    <@layout.emailParagraph><@layout.emailGreeting /></@layout.emailParagraph>
    <@layout.emailParagraph>${msg("edgePasswordChangedBody")}</@layout.emailParagraph>
    <@layout.emailMuted>${msg("edgePasswordChangedSecurity")}</@layout.emailMuted>
</@layout.emailLayout>
