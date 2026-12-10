#!/usr/bin/env bash
set -e

PR="$1"
REPO="$2"

if [ "$REPO" == "" ]; then
    REPO="keycloak/keycloak"
fi

function strip_html_comments() {
    local text="$1"
    perl -0pe 's/<!--.*?-->//gs' <<< "$text"
}

function parse_issues() {
    local text
    text=$(strip_html_comments "$1")
    printf '%s\n' "$text" | perl -ne '
      while (/(?i:\b(?:close|closes|closed|fix|fixes|fixed|resolve|resolves|resolved)\b):?[ \t]+(?:(?:(?<cro>[\w-]+)\/(?<crr>[\w-]+)#)|#|(?:https:\/\/github\.com\/(?<urlo>[\w-]+)\/(?<urlr>[\w-]+)\/issues\/))(?<num>\d+)\b/g) {
        my $owner = ($+{cro} // $+{urlo} // "");
        my $repo  = ($+{crr} // $+{urlr} // "");
        my $num   = $+{num};
        if (!$owner || "$owner/$repo" eq "'$REPO'") {
          print "$num\n";
        }
      }
    ' | sort -u -n || true
}

if [ "$PR" != "" ]; then
    PR_JSON=$(gh api "/repos/$REPO/pulls/$PR")
    PR_BODY=$(echo "$PR_JSON" | jq -r .body)
    PR_MERGE_COMMIT_SHA=$(echo "$PR_JSON" | jq -r .merge_commit_sha)

    ISSUES=$(parse_issues "$PR_BODY")
    if [ "$ISSUES" == "" ]; then
        COMMIT_JSON=$(gh api "/repos/$REPO/commits/$PR_MERGE_COMMIT_SHA")
        COMMIT_MESSAGE=$(echo "$COMMIT_JSON" | jq -r .commit.message)

        ISSUES=$(parse_issues "$COMMIT_MESSAGE")
    fi

    for i in $ISSUES; do
        echo "$i"
    done
fi
