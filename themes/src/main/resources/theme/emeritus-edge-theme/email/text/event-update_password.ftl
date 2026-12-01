<#import "template.ftl" as layout>
<@layout.emailLayout>
${msg("edgePasswordChangedTitle")}

<@layout.emailGreeting />

${msg("edgePasswordChangedBody")}

${msg("edgePasswordChangedSecurity")}
</@layout.emailLayout>
