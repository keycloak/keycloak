# Azure SQL Automation

This folder contains scripts, a composite action, and Ansible helpers to:
- Create an Azure SQL Server + database and the Keycloak DB user
- Provision an Azure VM and run Maven/Keycloak tasks on it (Ansible role)

---

## Prerequisites

Make sure that your Azure subscription is registered to use the `Microsoft.Sql` resource provider in order to create SQL resources. You can do this via the Azure Portal or Azure CLI:

```bash
# Ensure correct subscription is selected
az account set --subscription <your-subscription-id>

# Check registration status
az provider show --namespace Microsoft.Sql --query registrationState -o table

# Register the provider
az provider register --namespace Microsoft.Sql
```

---

## Files

### Azure-specific scripts
- **`azure_common.sh`** - Shared defaults and environment checks
- **`azure_create_sql.sh`** - Create resource group, server, database and DB user using Azure CLI + sqlcmd
- **`azure_vm_manager.sh`** - CLI wrapper to create/delete Azure VM and produce inventory via Ansible

### Common files shared with EC2 automation
- **`mvn_remote_runner.sh`** - Runs the existing `mvn.yml` Ansible playbook against the created Azure or EC2 VM
- **`keycloak_remote_installer.sh`** - Shell script that runs the Ansible playbook to install Keycloak on the provisioned VM
- **Ansible playbooks and roles** - Under `.github/scripts/ansible/roles/`

---

## GitHub Secrets and Configuration

### Azure login with OpenID Connect

Set the repository Actions secrets `AZURE_CLIENT_ID`, `AZURE_TENANT_ID`, and `AZURE_SUBSCRIPTION_ID`.
The service principal needs permission to create and delete test resource groups and their resources.
Microsoft Entra federated credentials determine which branches can authenticate to Azure.
An eligible CI run on an untrusted branch fails at Azure login before provisioning resources.

In the Entra app registration, open **Certificates & secrets > Federated credentials > Add credential** and select **GitHub Actions deploying Azure resources**.

1. Enter the GitHub **Organization** (owner), **Organization ID**, **Repository**, and **Repository ID**. Get both numeric IDs with `gh api repos/OWNER/REPO --jq '{owner_id: .owner.id, repo_id: .id}'`.
2. Select **Branch** as the **Entity type** and enter the **GitHub branch name**.
3. Check that the generated **Subject identifier** matches the [subject GitHub issues](https://docs.github.com/en/actions/reference/security/oidc#immutable-subject-claims). For a repository using the name-based format, select **Edit** and enter `repo:OWNER/REPO:ref:refs/heads/BRANCH`.
4. Give the credential a unique name and save it.

Replace `APPLICATION_CLIENT_ID` with the Entra app's client ID and `SUBJECT_IDENTIFIER` with the branch subject.

```bash
az ad app federated-credential create --id APPLICATION_CLIENT_ID --parameters '{
  "name": "github-main",
  "issuer": "https://token.actions.githubusercontent.com",
  "subject": "SUBJECT_IDENTIFIER",
  "audiences": ["api://AzureADTokenExchange"]
}'
```

For `keycloak/keycloak`, use exact branch credentials for `main` and `quarkus-next`.
The `main` credential covers both nightly AzureDB IT and Azure Delete.

For all `release/*` branches, add one [flexible federated credential (preview)](https://learn.microsoft.com/en-us/entra/workload-id/workload-identities-set-up-flexible-federated-identity-credential).
In **Add credential**, set **Federated credential scenario** to **Other issuer** and **Issuer** to `https://token.actions.githubusercontent.com`.
Under **Type**, select **Claims matching expression (Preview)** and paste the following expression into **Value**:

```text
claims['sub'] matches 'repo:keycloak/keycloak:ref:refs/heads/release/*' and claims['repository_id'] eq '11125589' and claims['repository_owner_id'] eq '4921466'
```

Set **Name** to `github-release-branches`, keep the default **Audience** (`api://AzureADTokenExchange`), and select **Add**.

Alternatively, create the release credential with Azure CLI and the Microsoft Graph beta API:

```bash
az rest --method post \
  --url "https://graph.microsoft.com/beta/applications(appId='APPLICATION_CLIENT_ID')/federatedIdentityCredentials" \
  --body "$(cat <<'JSON'
{
  "name": "github-release-branches",
  "issuer": "https://token.actions.githubusercontent.com",
  "audiences": ["api://AzureADTokenExchange"],
  "claimsMatchingExpression": {
    "languageVersion": 1,
    "value": "claims['sub'] matches 'repo:keycloak/keycloak:ref:refs/heads/release/*' and claims['repository_id'] eq '11125589' and claims['repository_owner_id'] eq '4921466'"
  }
}
JSON
)"
```

For a fork, add the Actions secrets in the fork and use its own Entra app registration.
Trust the fork's default branch for cleanup and any additional branch used for testing.

### Optional Variables (override defaults)

- **`AZURE_ADMIN_USER`** - SQL Server admin username *(default: `sqladmin`)*
- **`AZURE_DB_USER`** - Keycloak database username *(default: `keycloak`)*

### Optional Secrets (override auto-generated passwords)

- **`AZURE_ADMIN_PASSWORD`** - SQL Server admin password *(default: auto-generated)*
- **`AZURE_DB_PASSWORD`** - Keycloak database user password *(default: auto-generated)*