<!doctype html>
<html lang="en">
  <head>
    <meta charset="utf-8">
    <#-- with Keycloak's default Referrer-Policy (no-referrer), browsers may send the redeem request with "Origin: null", which the server refuses -->
    <meta name="referrer" content="same-origin">
    <title>Impersonation</title>
  </head>
  <body>
    <p id="failed" role="alert" hidden>Impersonation could not be started. Close this tab and impersonate the user again from the admin console.</p>
    <script type="module">
      const adminConsoleOrigins = [<#list adminConsoleOrigins as origin>"${origin?js_string}"<#sep>, </#list>].map((origin) => new URL(origin).origin);
      const opener = window.opener;
      const failed = document.getElementById("failed");
      const timeout = setTimeout(() => failed.hidden = false, 10000);

      window.addEventListener("message", async (event) => {
        const { type, code, verifier } = event.data ?? {};
        if (event.source !== opener || !adminConsoleOrigins.includes(event.origin)
            || type !== "kc-impersonation" || typeof code !== "string" || typeof verifier !== "string") {
          return;
        }
        clearTimeout(timeout);
        // On success the server sets the session cookies and redirects to the account console.
        const response = await fetch(location.href, { method: "POST", body: new URLSearchParams({ code, code_verifier: verifier }) })
          .catch(() => null);
        if (response?.redirected) {
          opener.postMessage("kc-impersonation-done", event.origin);
          location.replace(response.url);
        } else {
          opener.postMessage("kc-impersonation-failed", event.origin);
          failed.hidden = false;
        }
      });

      if (opener) {
        for (const origin of adminConsoleOrigins) {
          opener.postMessage("kc-impersonation-ready", origin);
        }
      } else {
        failed.hidden = false;
      }
    </script>
  </body>
</html>
