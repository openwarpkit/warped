#!/usr/bin/env bash
set -euo pipefail

root=$(pwd)
export RUNNER_TEMP
RUNNER_TEMP=$(mktemp -d)
cd "$RUNNER_TEMP"
export GITHUB_REPOSITORY=openwarpkit/warped GITHUB_EVENT_NAME=push
export TAG=v0.3 VERSION=0.3 GITHUB_REF=refs/tags/v0.3
export GITHUB_SHA=0123456789012345678901234567890123456789
export GITHUB_STEP_SUMMARY="$RUNNER_TEMP/summary"
unset GH_TOKEN GITHUB_TOKEN
mkdir dist
for name in SHA256SUMS THIRD_PARTY_NOTICES.md warped_0.3_{arm64-v8a,armeabi-v7a,x86_64,universal}.apk; do
  echo "$name" > "dist/$name"
done
echo fixture > notes.md
touch assets

gh() {
  case "$*" in
    "api --paginate "*)
      if [[ -f draft ]]; then echo 1; fi ;;
    *"--method POST "*)
      [[ "$*" == *"draft=true"* && "$*" == *"body=@notes.md"* ]]
      echo true > draft
      echo 1 ;;
    *"--method PATCH "*)
      [[ "$*" == *"draft=false"* && "$(wc -l < assets)" -eq 6 ]]
      echo false > draft ;;
    "release upload "*)
      [[ "$(cat draft)" = true ]]
      printf '%s\tsha256:%s\n' "$(basename "$4")" "$(sha256sum "$4" | cut -d ' ' -f1)" >> assets ;;
    *".tag_name") echo "$TAG" ;;
    *".author.login") echo 'github-actions[bot]' ;;
    *".prerelease") echo false ;;
    *".draft") cat draft ;;
    *".body") cat notes.md ;;
    *".html_url") echo fixture ;;
    *".sha") echo "$GITHUB_SHA" ;;
    *"@tsv") cat assets ;;
    *".digest")
      local name
      name=$(printf '%s\n' "$*" | cut -d '"' -f2)
      awk -v name="$name" '$1 == name {print $2}' assets ;;
    *) return 2 ;;
  esac
}
export -f gh
bash "$root/scripts/publish_android.sh" notes.md
test "$(cat draft)" = false
bash "$root/scripts/publish_android.sh" notes.md
test "$(wc -l < assets)" -eq 6
echo true > draft
echo mismatch > dist/warped_0.3_arm64-v8a.apk
if bash "$root/scripts/publish_android.sh" notes.md; then exit 1; fi
test "$(cat draft)" = true
echo "Publish, retry and mismatched asset checks passed"
