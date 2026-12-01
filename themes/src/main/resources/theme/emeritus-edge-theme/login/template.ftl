<#--
  Shared Emeritus Edge login layout.

  Keycloak login pages call this macro and provide the page-specific content
  through the nested "header", "form", and "info" sections. Keeping that
  contract means login, reset-password, and verification pages can share one
  branded shell while retaining Keycloak's page flow.
-->
<#macro registrationLayout bodyClass="" displayInfo=false displayMessage=true displayRequiredFields=false>
<#assign edgeCommonResourcesPath=url.resourcesPath?replace("/login/", "/common/")>
<!DOCTYPE html>
<html lang="en">
<head>
    <meta charset="UTF-8">
    <meta name="viewport" content="width=device-width, initial-scale=1">
    <title>${msg("loginTitle", (realm.displayNameHtml!''))}</title>
    <link rel="stylesheet" href="${edgeCommonResourcesPath}/css/edge-theme.css">
    <#if properties.stylesCommon?has_content>
        <#list properties.stylesCommon?split(' ') as style>
            <link rel="stylesheet" href="${url.resourcesCommonPath}/${style}">
        </#list>
    </#if>
    <#if properties.styles?has_content>
        <#list properties.styles?split(' ') as style>
            <link rel="stylesheet" href="${url.resourcesPath}/${style}">
        </#list>
    </#if>
    <script type="importmap">
        {
            "imports": {
                "rfc4648": "${url.resourcesCommonPath}/vendor/rfc4648/rfc4648.js"
            }
        }
    </script>
    <#if properties.scripts?has_content>
        <#list properties.scripts?split(' ') as script>
            <script src="${url.resourcesPath}/${script}" type="text/javascript"></script>
        </#list>
    </#if>
    <#if scripts??>
        <#list scripts as script>
            <script src="${script}" type="text/javascript"></script>
        </#list>
    </#if>
    <script type="module" src="${url.resourcesPath}/js/passwordVisibility.js"></script>
    <script type="module">
        <#outputformat "JavaScript">
        import { startSessionPolling } from ${(url.resourcesPath + "/js/authChecker.js")?c};

        startSessionPolling(
            ${url.ssoLoginInOtherTabsUrl?c}
        );
        </#outputformat>
    </script>
    <script type="module">
        document.addEventListener("click", (event) => {
            const link = event.target.closest("a[data-once-link]");

            if (!link) {
                return;
            }

            if (link.getAttribute("aria-disabled") === "true") {
                event.preventDefault();
                return;
            }

            const { disabledClass } = link.dataset;

            if (disabledClass) {
                link.classList.add(...disabledClass.trim().split(/\s+/));
            }

            link.setAttribute("role", "link");
            link.setAttribute("aria-disabled", "true");
        });
    </script>
    <#if authenticationSession??>
        <script type="module">
            <#outputformat "JavaScript">
            import { checkAuthSession } from ${(url.resourcesPath + "/js/authChecker.js")?c};

            checkAuthSession(
                ${authenticationSession.authSessionIdHash?c}
            );
            </#outputformat>
        </script>
    </#if>
</head>
<body class="${bodyClass}">
    <a class="edge-skip-link" href="#kc-content">${msg("edgeSkipToContent")}</a>
    <div class="edge-page">
        <aside class="edge-brand-panel" aria-label="Emeritus Edge">
            <a class="edge-brand" href="${url.loginUrl! '#'}">
                <img
                    class="edge-brand-mark"
                    src="${edgeCommonResourcesPath}/img/edge-placeholder-logo.svg"
                    alt="Emeritus Edge"
                >
                <span class="edge-brand-accent" aria-hidden="true"></span>
            </a>

            <div class="edge-brand-copy">
                <h1>${msg("edgeBrandHeadline")}</h1>
                <p>${msg("edgeBrandDescription")}</p>
            </div>

            <div class="edge-brand-steps" aria-label="Learning platform steps">
                <span class="edge-brand-step"><strong>1</strong>${msg("edgeBrandStep1")}</span>
                <span class="edge-brand-step"><strong>2</strong>${msg("edgeBrandStep2")}</span>
                <span class="edge-brand-step"><strong>3</strong>${msg("edgeBrandStep3")}</span>
            </div>
        </aside>

        <main id="kc-content" class="edge-main">
            <div id="kc-content-wrapper" class="edge-card">
                <h2 class="edge-heading"><#nested "header"></h2>

                <#if displayRequiredFields>
                    <p class="edge-help">${msg("requiredFields")}</p>
                </#if>

                <#if displayMessage && message?has_content>
                    <div class="edge-alert edge-alert--${message.type! 'info'}" role="status">
                        ${kcSanitize(message.summary)?no_esc}
                    </div>
                </#if>

                <#nested "form">

                <#if auth?has_content && auth.showTryAnotherWayLink()>
                    <form id="kc-select-try-another-way-form" class="edge-form" action="${url.loginAction}" method="post" novalidate>
                        <input type="hidden" name="tryAnotherWay" value="on">
                        <button id="try-another-way" class="edge-button edge-button--secondary" type="submit">
                            ${msg("doTryAnotherWay")}
                        </button>
                    </form>
                </#if>

                <#nested "socialProviders">

                <#if displayInfo>
                    <div class="edge-footer">
                        <#nested "info">
                    </div>
                </#if>
            </div>
        </main>
    </div>
</body>
</html>
</#macro>
