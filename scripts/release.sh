#!/usr/bin/env bash
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "${REPO_ROOT}"

usage() {
  cat <<'EOF'
Usage: scripts/release.sh <command> [args]

Commands:
  status
      Show current app version, latest GitHub release, and origin/master update channel.

  prepare <version> [--code N] [--date YYYY-MM-DD]
      Create chore/prepare-release-v<version> from master, bump app/build.gradle.kts,
      and add stub sections to CHANGELOG.md, WHATS_NEW*.md, and metadata changelog.

  check <version> [--prerelease]
      Validate version format, Gradle version, CHANGELOG.md, WHATS_NEW*.md,
      F-Droid changelog length (<= 500 chars), and that tag v<version> is unused.

  publish <version> [--prerelease] [--no-sync]
      Run checks on clean master, trigger .github/workflows/release.yml, wait for it
      to finish (reminding if the release environment awaits approval), and for stable
      releases run sync-latest automatically.

  sync-latest <version> [--no-merge]
      Download latest_version.json from GitHub Release v<version>, validate it, open
      a PR against master, wait for CI check, and merge it (unless --no-merge).
EOF
}

require_cmd() {
  command -v "$1" >/dev/null 2>&1 || {
    echo "Error: required command '$1' not found." >&2
    exit 1
  }
}

validate_version_format() {
  local ver="$1"
  if [[ ! "${ver}" =~ ^[0-9]+\.[0-9]+\.[0-9]+(-[A-Za-z0-9.]+)?$ ]]; then
    echo "Error: invalid version '${ver}' (expected e.g. 1.2.8 or 1.2.8-rc1)." >&2
    exit 1
  fi
}

require_clean_tree() {
  if [[ -n "$(git status --porcelain)" ]]; then
    echo "Error: working tree is not clean. Commit or stash changes first." >&2
    exit 1
  fi
}

read_gradle_versions() {
  python3 - <<'EOF'
import pathlib, re, sys
gradle = pathlib.Path("app/build.gradle.kts").read_text(encoding="utf-8")
codes = re.findall(r"^\s*versionCode\s*=\s*(\d+)\s*$", gradle, flags=re.MULTILINE)
names = re.findall(r'^\s*versionName\s*=\s*"([^"]+)"\s*$', gradle, flags=re.MULTILINE)
if len(codes) != 1 or len(names) != 1:
    sys.exit(f"Expected 1 versionCode and 1 versionName in app/build.gradle.kts (got {codes}, {names})")
print(f"{codes[0]} {names[0]}")
EOF
}

cmd_status() {
  require_cmd git
  require_cmd gh
  require_cmd python3
  read -r code name < <(read_gradle_versions)
  echo "app/build.gradle.kts: versionName=${name} versionCode=${code}"
  echo "Latest GitHub releases:"
  gh release list --limit 5
  echo "origin/master latest_version.json:"
  git fetch --quiet origin master
  git show origin/master:latest_version.json | python3 - <<'EOF'
import json, sys
data = json.load(sys.stdin)
ch = data.get("channels", [{}])[0]
sha = ch.get("sha256", "(missing)")
sha_disp = f"{sha[:12]}..." if len(sha) > 12 else sha
print(f"  channel={ch.get('name')} version={ch.get('latestVersionName')} code={ch.get('latestVersionCode')} sha256={sha_disp}")
EOF
}

cmd_prepare() {
  require_cmd git
  require_cmd python3
  local ver="${1:-}"
  [[ -n "${ver}" ]] || { usage; exit 1; }
  shift
  validate_version_format "${ver}"

  local custom_code=""
  local rel_date
  rel_date="$(date +%Y-%m-%d)"
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --code)
        custom_code="${2:-}"
        [[ "${custom_code}" =~ ^[0-9]+$ ]] || { echo "Error: --code requires an integer." >&2; exit 1; }
        shift 2
        ;;
      --date)
        rel_date="${2:-}"
        [[ "${rel_date}" =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}$ ]] || { echo "Error: --date requires YYYY-MM-DD." >&2; exit 1; }
        shift 2
        ;;
      *)
        echo "Error: unknown option '$1'." >&2
        exit 1
        ;;
    esac
  done

  require_clean_tree
  git fetch --quiet origin master
  git checkout master
  git pull --ff-only origin master

  read -r cur_code cur_name < <(read_gradle_versions)
  local new_code="${custom_code:-$((cur_code + 1))}"
  if (( new_code <= cur_code )); then
    echo "Error: new versionCode (${new_code}) must be greater than current (${cur_code})." >&2
    exit 1
  fi

  local branch="chore/prepare-release-v${ver}"
  git checkout -b "${branch}"

  VER="${ver}" CODE="${new_code}" DATE="${rel_date}" python3 - <<'EOF'
import os, pathlib, re, sys

ver = os.environ["VER"]
code = os.environ["CODE"]
rel_date = os.environ["DATE"]
is_pre = "-" in ver

gradle_path = pathlib.Path("app/build.gradle.kts")
gradle = gradle_path.read_text(encoding="utf-8")
gradle, c1 = re.subn(r"^(\s*versionCode\s*=\s*)\d+(\s*)$", rf"\g<1>{code}\g<2>", gradle, count=1, flags=re.MULTILINE)
gradle, c2 = re.subn(r'^(\s*versionName\s*=\s*")[^"]+("\s*)$', rf'\g<1>{ver}\g<2>', gradle, count=1, flags=re.MULTILINE)
if c1 != 1 or c2 != 1:
    sys.exit("Failed to update versionCode/versionName in app/build.gradle.kts")
gradle_path.write_text(gradle, encoding="utf-8")

def prepend_section(path: pathlib.Path, heading_line: str, body: str) -> None:
    text = path.read_text(encoding="utf-8")
    if re.search(rf"^##\s+{re.escape(ver)}(?:\s|\(|$)", text, flags=re.MULTILINE):
        print(f"Skipping {path}: section {ver} already exists.")
        return
    m = re.match(r"^(#[^\n]*\n\n)", text)
    if not m:
        sys.exit(f"Unexpected header format in {path}")
    updated = m.group(1) + f"{heading_line}\n\n{body}\n\n" + text[m.end():]
    path.write_text(updated, encoding="utf-8")
    print(f"Updated {path}")

heading = f"## {ver} ({rel_date})"
prepend_section(pathlib.Path("CHANGELOG.md"), heading, "- TODO: summarize technical changes for developers.")

notices_dir = pathlib.Path("app/src/main/assets/notices")
if not is_pre:
    prepend_section(notices_dir / "WHATS_NEW.md", heading, "- TODO: summarize user-facing changes in English.")
    for loc_path in sorted(notices_dir.glob("WHATS_NEW.*.md")):
        prepend_section(loc_path, heading, f"- TODO: translate user-facing changes ({loc_path.stem}).")

    store_log = pathlib.Path(f"metadata/en-US/changelogs/{code}.txt")
    if not store_log.exists():
        store_log.write_text("* TODO: concise store changelog (max 500 chars)\n", encoding="utf-8")
        print(f"Created {store_log}")
EOF

  echo
  echo "Prepared branch '${branch}' for v${ver} (versionCode=${new_code})."
  echo "Next steps:"
  echo "  1. Replace every TODO entry in CHANGELOG.md, WHATS_NEW*.md, and metadata/en-US/changelogs/${new_code}.txt"
  echo "  2. Run: ./scripts/release.sh check ${ver}"
  echo "  3. Commit, push, open a PR, wait for CI, and merge into master"
  echo "  4. Run: ./scripts/release.sh publish ${ver}"
}

cmd_check() {
  require_cmd git
  require_cmd python3
  local ver="${1:-}"
  [[ -n "${ver}" ]] || { usage; exit 1; }
  shift
  validate_version_format "${ver}"

  local is_pre="false"
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --prerelease) is_pre="true"; shift ;;
      *) echo "Error: unknown option '$1'." >&2; exit 1 ;;
    esac
  done

  if [[ "${is_pre}" == "false" && "${ver}" == *-* ]]; then
    echo "Error: pre-release version '${ver}' requires --prerelease." >&2
    exit 1
  fi

  if git ls-remote --exit-code --tags origin "refs/tags/v${ver}" >/dev/null 2>&1; then
    echo "Error: tag v${ver} already exists on origin." >&2
    exit 1
  fi

  VER="${ver}" IS_PRE="${is_pre}" python3 - <<'EOF'
import os, pathlib, re, sys

ver = os.environ["VER"]
is_pre = os.environ["IS_PRE"] == "true"

def extract_section(path: pathlib.Path, version: str) -> str:
    if not path.is_file():
        return ""
    text = path.read_text(encoding="utf-8")
    pattern = rf"^##\s+{re.escape(version)}(?:\s+\([^\n]*\))?\s*\n(.*?)(?=^##\s+|\Z)"
    m = re.search(pattern, text, flags=re.MULTILINE | re.DOTALL)
    return m.group(1).strip() if m else ""

errors = []
gradle = pathlib.Path("app/build.gradle.kts").read_text(encoding="utf-8")
codes = re.findall(r"^\s*versionCode\s*=\s*(\d+)\s*$", gradle, flags=re.MULTILINE)
names = re.findall(r'^\s*versionName\s*=\s*"([^"]+)"\s*$', gradle, flags=re.MULTILINE)
if len(codes) != 1 or len(names) != 1:
    errors.append(f"Expected 1 versionCode and 1 versionName in app/build.gradle.kts (got {codes}, {names}).")
    code = ""
else:
    code, name = codes[0], names[0]
    if name != ver:
        errors.append(f"app/build.gradle.kts versionName '{name}' != '{ver}'.")

changelog = extract_section(pathlib.Path("CHANGELOG.md"), ver)
if not changelog:
    errors.append(f"Missing or empty CHANGELOG.md section for '{ver}'.")
elif "TODO" in changelog:
    errors.append(f"CHANGELOG.md section for '{ver}' still contains TODO.")

notices_dir = pathlib.Path("app/src/main/assets/notices")
required_notices = [notices_dir / "WHATS_NEW.md"] + sorted(notices_dir.glob("WHATS_NEW.*.md"))
if not is_pre:
    for p in required_notices:
        sec = extract_section(p, ver)
        if not sec:
            errors.append(f"Missing or empty {p} section for '{ver}'.")
        elif "TODO" in sec:
            errors.append(f"{p} section for '{ver}' still contains TODO.")
    if code:
        store_log = pathlib.Path(f"metadata/en-US/changelogs/{code}.txt")
        if not store_log.is_file():
            errors.append(f"Missing store changelog {store_log}.")
        else:
            content = store_log.read_text(encoding="utf-8").strip()
            if not content:
                errors.append(f"Store changelog {store_log} is empty.")
            if "TODO" in content:
                errors.append(f"Store changelog {store_log} still contains TODO.")
            if len(content) > 500:
                errors.append(f"Store changelog {store_log} exceeds 500 chars ({len(content)}).")

if errors:
    for e in errors:
        print(f"Error: {e}", file=sys.stderr)
    sys.exit(1)

print(f"OK: release metadata valid for v{ver} (versionCode={code}, prerelease={is_pre}).")
EOF
}

cmd_sync_latest() {
  require_cmd git
  require_cmd gh
  require_cmd python3
  local ver="${1:-}"
  [[ -n "${ver}" ]] || { usage; exit 1; }
  shift
  validate_version_format "${ver}"

  local no_merge="false"
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --no-merge) no_merge="true"; shift ;;
      *) echo "Error: unknown option '$1'." >&2; exit 1 ;;
    esac
  done

  require_clean_tree
  local tmp_dir
  tmp_dir="$(mktemp -d)"
  trap "rm -rf -- $(printf '%q' "${tmp_dir}")" RETURN

  echo "Downloading latest_version.json from release v${ver}..."
  gh release download "v${ver}" --pattern "latest_version.json" --dir "${tmp_dir}" --clobber

  VER="${ver}" JSON_PATH="${tmp_dir}/latest_version.json" python3 - <<'EOF'
import json, os, pathlib, re, sys
ver = os.environ["VER"]
data = json.loads(pathlib.Path(os.environ["JSON_PATH"]).read_text(encoding="utf-8"))
channels = data.get("channels", [])
if len(channels) != 1:
    sys.exit(f"Expected 1 channel in latest_version.json, got {len(channels)}")
ch = channels[0]
if ch.get("name") != "release":
    sys.exit(f"Unexpected channel name: {ch.get('name')}")
if ch.get("latestVersionName") != ver:
    sys.exit(f"latestVersionName '{ch.get('latestVersionName')}' != '{ver}'")
if "urls" in ch:
    sys.exit("Unexpected 'urls' field in channel")
if not re.fullmatch(r"[0-9a-f]{64}", ch.get("sha256", "")):
    sys.exit(f"Invalid or missing sha256: {ch.get('sha256')!r}")
expected_url = f"https://github.com/SimpleSoftwareLTDA/SimpleBrowser/releases/download/v{ver}/simple-browser-{ver}-generic.apk"
if ch.get("url") != expected_url:
    sys.exit(f"Unexpected url: {ch.get('url')} != {expected_url}")
print(f"Validated latest_version.json for v{ver} (code={ch.get('latestVersionCode')}, sha256={ch['sha256'][:12]}...).")
EOF

  git fetch --quiet origin master
  local branch="chore/sync-latest-version-v${ver}"
  git checkout -B "${branch}" origin/master
  cp "${tmp_dir}/latest_version.json" latest_version.json

  if git diff --quiet -- latest_version.json; then
    echo "latest_version.json on origin/master is already up to date for v${ver}."
    git checkout master
    git branch -D "${branch}" >/dev/null 2>&1 || true
    return 0
  fi

  git add latest_version.json
  git commit -m "Update latest_version.json for v${ver}"
  git push -u origin "${branch}"

  local pr_url
  pr_url="$(gh pr create \
    --base master \
    --head "${branch}" \
    --title "Update latest_version.json for v${ver}" \
    --body "Syncs the auto-update metadata generated by the Release workflow for \`v${ver}\` (with verified SHA-256 checksum).")"
  echo "Opened PR: ${pr_url}"

  if [[ "${no_merge}" == "true" ]]; then
    echo "Leaving PR open (--no-merge)."
    return 0
  fi

  echo "Waiting for CI checks on ${pr_url}..."
  for _ in $(seq 1 20); do
    if gh pr checks "${pr_url}" >/dev/null 2>&1 || gh pr view "${pr_url}" --json statusCheckRollup --jq '.statusCheckRollup | length' | grep -qv '^0$'; then
      break
    fi
    sleep 3
  done
  gh pr checks "${pr_url}" --watch
  gh pr merge "${pr_url}" --merge --delete-branch
  git checkout master
  git pull --ff-only origin master
  trap - RETURN
  echo "Synced latest_version.json for v${ver} to master."
}

cmd_publish() {
  require_cmd git
  require_cmd gh
  require_cmd python3
  local ver="${1:-}"
  [[ -n "${ver}" ]] || { usage; exit 1; }
  shift
  validate_version_format "${ver}"

  local rel_type="release"
  local pre_flag=()
  local do_sync="true"
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --prerelease) rel_type="pre-release"; pre_flag=(--prerelease); do_sync="false"; shift ;;
      --no-sync) do_sync="false"; shift ;;
      *) echo "Error: unknown option '$1'." >&2; exit 1 ;;
    esac
  done

  require_clean_tree
  git fetch --quiet origin master
  local cur_branch
  cur_branch="$(git rev-parse --abbrev-ref HEAD)"
  if [[ "${cur_branch}" != "master" ]]; then
    echo "Error: publish must run from 'master' (currently on '${cur_branch}')." >&2
    exit 1
  fi
  local local_sha remote_sha
  local_sha="$(git rev-parse HEAD)"
  remote_sha="$(git rev-parse origin/master)"
  if [[ "${local_sha}" != "${remote_sha}" ]]; then
    echo "Error: local master (${local_sha:0:8}) differs from origin/master (${remote_sha:0:8}). Pull/sync first." >&2
    exit 1
  fi

  cmd_check "${ver}" "${pre_flag[@]}"

  local before_id
  before_id="$(gh run list --workflow release.yml --branch master --limit 1 --json databaseId --jq '.[0].databaseId // 0')"

  echo "Dispatching release.yml for v${ver} (${rel_type})..."
  gh workflow run release.yml --ref master -f "version=${ver}" -f "prerelease=${rel_type}"

  local run_id=""
  for _ in $(seq 1 20); do
    sleep 3
    run_id="$(gh run list --workflow release.yml --branch master --limit 5 --json databaseId,event --jq "map(select(.event == \"workflow_dispatch\" and .databaseId > ${before_id})) | .[0].databaseId // empty")"
    if [[ -n "${run_id}" ]]; then
      break
    fi
  done
  if [[ -z "${run_id}" ]]; then
    echo "Error: could not locate newly dispatched release.yml run. Check GitHub Actions UI." >&2
    exit 1
  fi

  local run_url
  run_url="$(gh run view "${run_id}" --json url --jq '.url')"
  echo "Workflow run started: ${run_url}"

  local notified_waiting="false"
  while true; do
    read -r status conclusion < <(gh run view "${run_id}" --json status,conclusion --jq '"\(.status) \(if (.conclusion // "") == "" then "none" else .conclusion end)"')
    case "${status}" in
      completed)
        if [[ "${conclusion}" != "success" ]]; then
          echo "Error: release workflow finished with conclusion '${conclusion}': ${run_url}" >&2
          exit 1
        fi
        echo "Release workflow succeeded: ${run_url}"
        break
        ;;
      waiting)
        if [[ "${notified_waiting}" == "false" ]]; then
          echo "Action required: approve the 'release' environment deployment at ${run_url}"
          notified_waiting="true"
        fi
        ;;
    esac
    sleep 15
  done

  if [[ "${do_sync}" == "true" ]]; then
    cmd_sync_latest "${ver}"
  else
    echo "Skipping latest_version.json sync (${rel_type})."
  fi
}

subcmd="${1:-}"
shift || true
case "${subcmd}" in
  status) cmd_status "$@" ;;
  prepare) cmd_prepare "$@" ;;
  check) cmd_check "$@" ;;
  publish) cmd_publish "$@" ;;
  sync-latest) cmd_sync_latest "$@" ;;
  -h|--help|help|"") usage ;;
  *) echo "Error: unknown command '${subcmd}'." >&2; usage; exit 1 ;;
esac
