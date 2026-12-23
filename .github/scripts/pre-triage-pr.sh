#!/usr/bin/env bash
set -euo pipefail

DRY_RUN="${DRY_RUN:-false}"
PR_NUMBER="${PR_NUMBER:-}"
REPO="${REPO:-${GITHUB_REPOSITORY:-keycloak/keycloak}}"

REPO_SET=false

while [[ $# -gt 0 ]]; do
  case "$1" in
    --dry-run|-n)
      DRY_RUN=true
      shift
      ;;
    -h|--help)
      echo "Usage: $0 [--dry-run] [PR_NUMBER] [REPO]"
      echo "Validates that a pull request has linked issue(s) matching Keycloak requirements."
      exit 0
      ;;
    *)
      if [ -z "$PR_NUMBER" ]; then
        PR_NUMBER="$1"
      elif [ "$REPO_SET" = false ]; then
        REPO="$1"
        REPO_SET=true
      else
        echo "Unexpected argument: $1" >&2
        echo "Usage: $0 [--dry-run] [PR_NUMBER] [REPO]" >&2
        exit 1
      fi
      shift
      ;;
  esac
done

if [ "$DRY_RUN" = "1" ] || [ "$DRY_RUN" = "true" ]; then
  DRY_RUN=true
else
  DRY_RUN=false
fi

if [ -z "$PR_NUMBER" ]; then
  echo "Error: PR_NUMBER is required" >&2
  echo "Usage: $0 [--dry-run] [PR_NUMBER] [REPO]" >&2
  exit 1
fi

if [ -z "${PR_BODY+x}" ]; then
  PR_BODY=$(gh api "repos/$REPO/pulls/$PR_NUMBER" --jq '.body // ""')
fi

FAILED=0
ERRORS=""
MARKER="<!-- pre-triage-linked-issues -->"
SKIP_LABEL="skip-issue-check"

HAS_SKIP_LABEL=$(gh api "repos/$REPO/issues/$PR_NUMBER/labels" \
  --jq ".[] | select(.name == \"$SKIP_LABEL\") | .name" | head -1 || true)

# Append an error message to the ERRORS list and emit a CI annotation.
add_error() {
  if [ "${GITHUB_ACTIONS:-}" = "true" ]; then
    echo "::error::$1"
  else
    echo "Error: $1" >&2
  fi
  ERRORS="${ERRORS}"$'\n'"- $1"
  FAILED=1
}

# Remove HTML comments from markdown text so hidden examples/templates
# do not count as linked issues.
strip_html_comments() {
  local text="$1"
  perl -0pe 's/<!--.*?-->//gs' <<< "$text"
}

# Extract linked issue references from a block of text.
# Accepts all GitHub closing keywords (case-insensitive, with optional colon) followed by
# same-repo (#NNN), cross-repo (owner/repo#NNN), or URL references.
# Outputs one reference per line in the format "owner/repo#NNN".
extract_issues() {
  local text="$1"
  printf '%s\n' "$text" | perl -ne '
    # Match GitHub closing keywords followed by a same-repo (#NNN),
    # cross-repo (owner/repo#NNN), or URL issue reference.
    while (/(?i:\b(?:close|closes|closed|fix|fixes|fixed|resolve|resolves|resolved)\b):?[ \t]+(?:(?:(?<cro>[\w-]+)\/(?<crr>[\w-]+)#)|#|(?:https:\/\/github\.com\/(?<urlo>[\w-]+)\/(?<urlr>[\w-]+)\/issues\/))(?<num>\d+)\b/g) {
      my $owner = ($+{cro} // $+{urlo} // "");
      my $repo  = ($+{crr} // $+{urlr} // "");
      my $num   = $+{num};
      if ($owner && $repo) {
        print "$owner/$repo#$num\n";
      } else {
        print "'$REPO'#$num\n";
      }
    }
  ' | sort -u || true
}

if [ -z "$HAS_SKIP_LABEL" ]; then
  # --- Check PR description ---
  PR_BODY_NO_COMMENTS=$(strip_html_comments "$PR_BODY")
  PR_ISSUES=$(extract_issues "$PR_BODY_NO_COMMENTS")

  if [ -z "$PR_ISSUES" ]; then
    add_error "PR description must contain a linked issue (e.g. 'Closes #NNN')"
  fi

  # Collect issue references from every commit message in the current shell so
  # that add_error failures are not lost inside a command-substitution subshell.
  ALL_COMMIT_ISSUES=""
  while IFS= read -r sha; do
    if ! commit_msg=$(gh api "repos/$REPO/git/commits/$sha" --jq '.message' 2>&1); then
      add_error "Failed to retrieve commit message for $sha: $commit_msg - the workflow will need to be rerun"
      continue
    fi
    issues=$(extract_issues "$commit_msg")
    ALL_COMMIT_ISSUES="${ALL_COMMIT_ISSUES}"$'\n'"${issues}"
  done < <(gh api --paginate "repos/$REPO/pulls/$PR_NUMBER/commits" --jq '.[].sha')
  COMMIT_ISSUES=$(printf '%s\n' "$ALL_COMMIT_ISSUES" | sort -u | grep -v '^$' || true)

  # TODO: determine if there are potential timing issues with querying closingIssuesReferences
  # - it's not clear that they will be updated prior to when the workflow runs
  # TODO: there's no PR event for manually linking/unlinking issues, so this check can be out-of-sync after that

  # Parse GraphQL closingIssuesReferences into owner/repo#NNN<TAB>closed<TAB>expired-by-bot.
  # Derive the plain ref list with: parse_closing_refs ... | cut -f1
  parse_closing_refs() {
    local json="$1"
    printf '%s\n' "$json" | jq -r '
      .data.repository.pullRequest.closingIssuesReferences.nodes[]
      | "\(.repository.owner.login)/\(.repository.name)#\(.number)\t\(.closed)\t\(.labels.nodes | map(.name) | contains(["status/expired-by-bot"]))"
    ' 2>/dev/null | sort -u || true
  }

  # Extract repo info from REPO (format: owner/repo)
  REPO_OWNER="${REPO%%/*}"
  REPO_NAME="${REPO##*/}"

  # Query GitHub for closing issue references
  CLOSING_ISSUES_WITH_STATE=""
  CLOSING_ISSUES_REFERENCES=""
  if ! CLOSING_ISSUES_REFERENCES_RAW=$(
    gh api graphql \
      -F owner="$REPO_OWNER" \
      -F repo="$REPO_NAME" \
      -F prNumber="$PR_NUMBER" \
      -f query='
        query($owner: String!, $repo: String!, $prNumber: Int!) {
          repository(owner: $owner, name: $repo) {
            pullRequest(number: $prNumber) {
              closingIssuesReferences(first: 50) {
                nodes {
                  number
                  closed
                  labels(first: 50) {
                    nodes { name }
                  }
                  repository {
                    owner { login }
                    name
                  }
                }
              }
            }
          }
        }
      ' 2>&1
  ); then
    add_error "Failed to query closing issue references: $CLOSING_ISSUES_REFERENCES_RAW - the workflow will need to be rerun"
  else
    CLOSING_ISSUES_WITH_STATE=$(parse_closing_refs "$CLOSING_ISSUES_REFERENCES_RAW")
    CLOSING_ISSUES_REFERENCES=$(printf '%s\n' "$CLOSING_ISSUES_WITH_STATE" | cut -f1)
  fi

  HAS_EXPIRED_ISSUE=0
  if [ "$FAILED" -eq 0 ]; then
    while IFS= read -r ref; do
      [ -z "$ref" ] && continue
      issue_repo="${ref%%#*}"
      if [ "$issue_repo" != "$REPO" ]; then
        # TODO: uncomment to disallow even manual links to other repos
        # add_error "Manually linked issue $ref is from a different repository, please remove it."
        continue
      fi

      # Find matching line: owner/repo#NNN<TAB>closed<TAB>expired-by-bot
      state_line=$(printf '%s\n' "$CLOSING_ISSUES_WITH_STATE" | awk -F'\t' -v ref="$ref" '$1 == ref { print; exit }')

      is_closed=$(printf '%s\n' "$state_line" | cut -f2)
      is_expired=$(printf '%s\n' "$state_line" | cut -f3)
      if [ "$is_expired" = "true" ]; then
        HAS_EXPIRED_ISSUE=1
      fi
      if [ "$is_closed" = "true" ] && [ "$is_expired" != "true" ]; then
        add_error "Issue $ref is not open (current state: closed)"
        continue
      fi

      if ! printf '%s\n' "$PR_ISSUES" | grep -Fxq -- "$ref"; then
        add_error "Issue $ref is a manually linked GitHub issue, but it's not in the PR description."
      fi
    done <<< "$CLOSING_ISSUES_REFERENCES"
  fi

  if [ "$FAILED" -eq 0 ]; then
    while IFS= read -r ref; do
      [ -z "$ref" ] && continue
      issue_repo="${ref%%#*}"
      if [ "$issue_repo" != "$REPO" ]; then
        add_error "Issue $ref in the PR description is from a different repository - do not use a closing keyword with it."
        continue
      fi
      if ! printf '%s\n' "$CLOSING_ISSUES_REFERENCES" | grep -Fxq -- "$ref"; then
        add_error "$ref is linked in the PR description but is not an issue - do not use a closing keyword with it."
        continue
      fi
      if ! printf '%s\n' "$COMMIT_ISSUES" | grep -Fxq -- "$ref"; then
        add_error "Issue $ref is linked in the PR description but not in a commit message"
        continue
      fi
    done <<< "$PR_ISSUES"
  fi

  if [ "$FAILED" -eq 0 ]; then
    while IFS= read -r ref; do
      [ -z "$ref" ] && continue
      if ! printf '%s\n' "$PR_ISSUES" | grep -Fxq -- "$ref"; then
        issue_repo="${ref%%#*}"
        if [ "$issue_repo" != "$REPO" ]; then
          add_error "Issue $ref in the commit messages is from a different repository - do not use a closing keyword with it."
        else
          # TODO: could check if this is a valid issue - once added to the PR description, it will be validated though
          add_error "$ref is linked in the commit messages but not in the PR description."
        fi
      fi
    done <<< "$COMMIT_ISSUES"
  fi
else
  echo "skipping linked issue check"
fi

# --- Find last existing bot comment with our marker ---
# --paginate with --jq applies the filter per-page so all pages are searched.
EXISTING_COMMENT_ID=$(gh api --paginate "repos/$REPO/issues/$PR_NUMBER/comments" \
  --jq '.[] | select(.user.login == "github-actions[bot]" and (.body | contains("'"$MARKER"'"))) | .id' \
  | tail -n1)

if [ -n "$EXISTING_COMMENT_ID" ]; then
  if [ "$DRY_RUN" = "true" ]; then
    echo "[DRY-RUN] Would delete existing bot comment ID $EXISTING_COMMENT_ID"
  else
    gh api "repos/$REPO/issues/comments/$EXISTING_COMMENT_ID" -X DELETE
  fi
fi

if [ "$FAILED" -ne 0 ]; then
  COMMENT_BODY="${MARKER}
Thank you for contributing this PR. The following linked issue checks failed:
${ERRORS}

Please refer to [CONTRIBUTING.md](https://github.com/${REPO}/blob/main/CONTRIBUTING.md) for requirements."

  if [ "$DRY_RUN" = "true" ]; then
    echo "[DRY-RUN] Validation failed. Would post comment to PR #$PR_NUMBER:"
    echo "$COMMENT_BODY"
    echo "[DRY-RUN] Would add label 'action/waiting-for-author' to PR #$PR_NUMBER"
  else
    gh pr comment "$PR_NUMBER" -R "$REPO" --body "$COMMENT_BODY"
    gh pr edit "$PR_NUMBER" -R "$REPO" --add-label "action/waiting-for-author"
  fi
  exit 1
else
  echo "All linked issue checks passed."
  if [ "$DRY_RUN" = "true" ]; then
    echo "[DRY-RUN] Would remove label 'action/waiting-for-author' from PR #$PR_NUMBER"
    if [ "${HAS_EXPIRED_ISSUE:-0}" -eq 1 ]; then
      echo "[DRY-RUN] Would add label 'status/issue-expired' to PR #$PR_NUMBER"
    else
      echo "[DRY-RUN] Would remove label 'status/issue-expired' from PR #$PR_NUMBER"
    fi
  else
    gh pr edit "$PR_NUMBER" -R "$REPO" --remove-label "action/waiting-for-author"
    if [ "${HAS_EXPIRED_ISSUE:-0}" -eq 1 ]; then
      gh pr edit "$PR_NUMBER" -R "$REPO" --add-label "status/issue-expired"
    else
      gh pr edit "$PR_NUMBER" -R "$REPO" --remove-label "status/issue-expired"
    fi
  fi
fi
