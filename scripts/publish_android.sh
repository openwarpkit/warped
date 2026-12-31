#!/usr/bin/env bash
set -euo pipefail

notes=$1
test -s "$notes"
test "$GITHUB_REPOSITORY" = openwarpkit/warped
test "$GITHUB_EVENT_NAME" = push
test "$GITHUB_REF" = "refs/tags/$TAG"
[[ "$TAG" =~ ^(android-)?v[0-9]+\.[0-9]+(\.[0-9]+)?$ ]]
[[ "$GITHUB_SHA" =~ ^[0-9a-f]{40}$ ]]
api="repos/$GITHUB_REPOSITORY/releases"
id=$(gh api --paginate "$api?per_page=100" --jq ".[] | select(.tag_name == \"$TAG\") | .id")
if [[ -z "$id" ]]; then
  id=$(gh api "$api" --method POST -f tag_name="$TAG" -f name="v$VERSION" \
    -f target_commitish="$GITHUB_SHA" -F draft=true -F "body=@$notes" --jq .id)
fi
[[ "$id" =~ ^[0-9]+$ ]]
endpoint="$api/$id"
test "$(gh api "$endpoint" --jq .tag_name)" = "$TAG"
test "$(gh api "$endpoint" --jq .author.login)" = 'github-actions[bot]'
test "$(gh api "$endpoint" --jq .prerelease)" = false
draft=$(gh api "$endpoint" --jq .draft)
files=(dist/SHA256SUMS dist/THIRD_PARTY_NOTICES.md)
for abi in arm64-v8a armeabi-v7a x86_64 universal; do
  files+=("dist/warped_${VERSION}_$abi.apk")
done

for path in "${files[@]}"; do
  name=$(basename "$path")
  digest=$(gh api "$endpoint" --jq ".assets[] | select(.name == \"$name\") | .digest")
  if [[ -z "$digest" && "$draft" = true ]]; then
    gh release upload "$TAG" "$path"
  else
    test "$digest" = "sha256:$(sha256sum "$path" | cut -d ' ' -f1)"
  fi
done

verify_assets() {
  gh api "$endpoint" --jq '.assets[] | [.name, .digest] | @tsv' > "$RUNNER_TEMP/assets.tsv"
  test "$(wc -l < "$RUNNER_TEMP/assets.tsv")" -eq "${#files[@]}"
  for path in "${files[@]}"; do
    printf -v expected '%s\tsha256:%s' "$(basename "$path")" "$(sha256sum "$path" | cut -d ' ' -f1)"
    grep -Fxq "$expected" "$RUNNER_TEMP/assets.tsv"
  done
}

verify_assets
if [[ "$draft" = true ]]; then
  test "$(gh api "repos/$GITHUB_REPOSITORY/commits/$TAG" --jq .sha)" = "$GITHUB_SHA"
  gh api "$endpoint" --method PATCH -F "body=@$notes" -F draft=false --silent
fi
test "$(gh api "$endpoint" --jq .draft)" = false
test "$(gh api "$endpoint" --jq .body | tr -d '\r')" = "$(cat "$notes")"
verify_assets
gh api "$endpoint" --jq .html_url >> "$GITHUB_STEP_SUMMARY"
