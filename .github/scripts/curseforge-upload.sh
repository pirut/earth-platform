#!/usr/bin/env bash
# Uploads one Minecraft 1.20.1 build's jars to CurseForge: the shared Forge and NeoForge jar, and the
# Fabric jar if the build has one. Used by release.yml on the mc/1.20.1 branch.
# Usage: curseforge-upload.sh <folder with earthplatform-$TAG.jar and earthplatform-fabric-$TAG.jar>
# Environment: TAG (combined-NN-mc1.20.1), VERSION (0.1.0-beta.NN), CURSEFORGE_TOKEN, CURSEFORGE_PROJECT,
# GITHUB_REPOSITORY. Changelog: docs/release/notes/$TAG.md from the checkout, else the same name
# without -mc1.20.1 (combined-NN.md).
# Skips with a notice when the token or project id is missing. CURSEFORGE_DRY_RUN=1 checks the token
# and looks up the tags but uploads nothing.
set -euo pipefail
if [ -z "${CURSEFORGE_TOKEN:-}" ] || [ -z "${CURSEFORGE_PROJECT:-}" ]; then
  echo "::notice::No CURSEFORGE_TOKEN secret or CURSEFORGE_PROJECT variable, so $TAG was not uploaded to CurseForge."
  exit 0
fi
api=https://minecraft.curseforge.com/api
agent="$GITHUB_REPOSITORY release workflow"
dist="${1:-dist}"
get() { curl -sS --fail-with-body -A "$agent" -H "X-Api-Token: $CURSEFORGE_TOKEN" "$api/$1"; }
get game/version-types > cf-types.json || { cat cf-types.json; echo "::error::CurseForge refused the token."; exit 1; }
get game/versions > cf-versions.json || { cat cf-versions.json; echo "::error::Could not read CurseForge game versions."; exit 1; }
id_of() { # name type-slug-pattern: CurseForge's id for a game version, loader, Java or side tag
  jq -r --arg n "$1" --arg t "$2" --slurpfile types cf-types.json \
    '($types[0] | map(select(.slug | test($t))) | map(.id)) as $ids
     | map(select(.name == $n and ((.gameVersionTypeID as $g | $ids | index($g)) != null))) | .[0].id // empty' cf-versions.json
}
need() { id=$(id_of "$1" "$2"); [ -n "$id" ] || { echo "::error::CurseForge has no '$1' tag." >&2; return 1; }; echo "$id"; }
minecraft=$(need 1.20.1 '^minecraft-1-20$') || exit 1
forge=$(need Forge '^modloader$') || exit 1
neoforge=$(need NeoForge '^modloader$') || exit 1
fabric=$(need Fabric '^modloader$') || exit 1
quilt=$(id_of Quilt '^modloader$')
# Java and side tags only help players filter; leave them off if CurseForge renames them.
extras=$(for tag in "Java 17:^java$" "Client:^environment$" "Server:^environment$"; do id_of "${tag%%:*}" "${tag#*:}"; done | jq -sc '.')
# Notes for combined-NN-mc1.20.1 are docs/release/notes/combined-NN.md unless the tag has its own.
notes="docs/release/notes/$TAG.md"; [ -f "$notes" ] || notes="docs/release/notes/${TAG%-mc1.20.1}.md"
if [ -f "$notes" ]; then changelog=$(cat "$notes"); else changelog="Earth Platform $TAG"; fi
# Store channel is Beta for 0.1.0-alpha.N and 0.1.0-beta.N. The "-alpha" in the version
# string is the build scheme, not the CurseForge release type. A version with no
# alpha, beta, or prototype suffix (the first stable 0.1.0) is a release.
# The Modrinth step in release.yml uses this same rule. Both jars share $type.
case "$VERSION" in *-beta.*|*-alpha.*|*prototype*) type=beta ;; *) type=release ;; esac
upload() { # display-name jar game-version-ids-json relations-json
  jq -n --arg name "$1" --arg changelog "$changelog" --arg type "$type" \
    --argjson versions "$3" --argjson extras "$extras" --argjson relations "$4" \
    '{displayName: $name, changelog: $changelog, changelogType: "markdown", releaseType: $type,
      gameVersions: ($versions + $extras), relations: {projects: $relations}}' > curseforge-file.json
  if [ "${CURSEFORGE_DRY_RUN:-}" = 1 ]; then
    echo "Dry run, not uploaded: $2 with"; jq -c 'del(.changelog)' curseforge-file.json; return 0
  fi
  curl -sS --fail-with-body -A "$agent" -H "X-Api-Token: $CURSEFORGE_TOKEN" \
    -F "metadata=<curseforge-file.json;type=application/json" \
    -F "file=@$dist/$2;type=application/java-archive" \
    "$api/projects/$CURSEFORGE_PROJECT/upload-file" > curseforge-response.json \
    || { cat curseforge-response.json; echo; echo "::error::CurseForge upload of $2 failed."; exit 1; }
  echo "Uploaded $2 to CurseForge as file $(jq -r .id curseforge-response.json). It goes live after CurseForge's review."
}
# One jar runs on Forge 47 and NeoForge 47.1 (1.20.1); Embeddium and Oculus are their Sodium and Iris.
upload "Earth Platform $VERSION for 1.20.1 (Forge/NeoForge)" "earthplatform-$TAG.jar" "[$minecraft, $forge, $neoforge]" \
  '[{"slug": "embeddium", "type": "optionalDependency"}, {"slug": "oculus", "type": "optionalDependency"}]'

if [ ! -f "$dist/earthplatform-fabric-$TAG.jar" ]; then echo "$TAG has no Fabric jar."; exit 0; fi
upload "Earth Platform $VERSION for 1.20.1 (Fabric)" "earthplatform-fabric-$TAG.jar" "$(jq -nc --argjson q "${quilt:-null}" "[$minecraft, $fabric, \$q] | map(select(. != null))")" \
  '[{"slug": "fabric-api", "type": "requiredDependency"}, {"slug": "sodium", "type": "optionalDependency"}, {"slug": "irisshaders", "type": "optionalDependency"}]'
