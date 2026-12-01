# AWS access for CI

The `AuroraDB IT` job in `ci.yml` and the `aurora-delete.yml` workflow create and delete AWS resources.
They authenticate with GitHub OIDC federation and assume an IAM role.
No long-lived AWS access keys are stored in the repository secrets.

## How it works

1. The job requests an OIDC token from GitHub, which needs `id-token: write` in the job permissions.
2. `aws-actions/configure-aws-credentials` exchanges the token for temporary credentials of the role in the repository variable `AWS_AURORA_ROLE_ARN`.
3. The credentials are exported as environment variables, so the `aws` CLI and the Ansible/boto3 scripts use them without further configuration.

If `AWS_AURORA_ROLE_ARN` is not set, for example in forks, the Aurora job is skipped.
The job is also skipped for pull requests.

## Setup in AWS

1. Create an IAM OIDC identity provider for `https://token.actions.githubusercontent.com` with the audience `sts.amazonaws.com`.
2. Create an IAM role with a trust policy for that provider.
   Restrict the `sub` claim to the repository and refs that are allowed to run the job, for example `repo:keycloak/keycloak:ref:refs/heads/main`.
   Keep the `aud` condition set to `sts.amazonaws.com`.
3. Set the maximum session duration of the role to at least 3 hours, as the workflow requests `role-duration-seconds: 10800`.
4. Attach a permission policy that allows only what `aurora_create.sh`, `aurora_delete.sh` and the `aws_ec2` Ansible role need in EC2, VPC and RDS.
5. Set the repository variable `AWS_AURORA_ROLE_ARN` to the ARN of the role.

`aurora-delete.yml` is started with `gh workflow run` on the ref of the original run.
The trust policy therefore needs to allow the `sub` claim for that ref as well.

## Running the job in a fork

The job also runs in a fork on pushes, as long as the fork has its own AWS setup:

1. Create the OIDC provider and the role in your own AWS account as described above.
   In the trust policy, use your fork in the `sub` claim, for example `repo:<user>/keycloak:ref:refs/heads/<branch>`, or `repo:<user>/keycloak:*` for a throwaway account.
2. In the fork, set the repository variable `AWS_AURORA_ROLE_ARN` under Settings, Secrets and variables, Actions, Variables.
3. Enable GitHub Actions in the fork and push a branch.

The resources are created in your AWS account and incur costs.
Check that `aurora-delete.yml` ran after the job, and delete leftover resources manually otherwise.

## References

* [Configuring OpenID Connect in Amazon Web Services](https://docs.github.com/en/actions/how-tos/secure-your-work/security-harden-deployments/oidc-in-aws)
* [aws-actions/configure-aws-credentials](https://github.com/aws-actions/configure-aws-credentials)
