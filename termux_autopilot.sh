#!/data/data/com.termux/files/usr/bin/bash
set -euo pipefail
[ -f ~/.bashrc ] && source ~/.bashrc || true

# 1. Load saved GH_TOKEN or prompt once and save permanently to ~/.bashrc
TOKEN="${GH_TOKEN:-${GITHUB_TOKEN:-}}"
if [ -z "$TOKEN" ]; then
  read -rsp "Paste your GitHub token (ghp_...): " TOKEN
  echo ""
  if [ -z "$TOKEN" ]; then
    echo "ERROR: No token entered."
    exit 1
  fi
  echo "export GH_TOKEN=\"${TOKEN}\"" >> ~/.bashrc
  export GH_TOKEN="$TOKEN"
  echo ">>> Saved GH_TOKEN permanently to ~/.bashrc"
fi

# 2. Auto-detect GitHub username from token & ensure repo exists
GH_USER=$(curl -sS -H "Authorization: Bearer $TOKEN" https://api.github.com/user | jq -r '.login // empty')
if [ -z "$GH_USER" ]; then
  echo "ERROR: Invalid GitHub token or no internet connection."
  exit 1
fi

REPO_NAME="InfiGuard"
REPO_SLUG="${1:-${GH_USER}/${REPO_NAME}}"

curl -sS -H "Authorization: Bearer $TOKEN" -H "Accept: application/vnd.github+json" \
  "https://api.github.com/user/repos" -d "{\"name\":\"${REPO_NAME}\",\"private\":false}" >/dev/null 2>&1 || true

# 3. Configure git & remote
if [ ! -d ".git" ]; then
  git init -b main
fi
git config user.name "$GH_USER"
git config user.email "${GH_USER}@users.noreply.github.com"
REMOTE_URL="https://x-access-token:${TOKEN}@github.com/${REPO_SLUG}.git"
git remote add origin "$REMOTE_URL" 2>/dev/null || git remote set-url origin "$REMOTE_URL"

# 4. Persistent incremental version (survives fresh ZIP unzips!)
COUNTER_FILE="$HOME/.infiguard_build_num"
LAST_SAVED=0
[ -f "$COUNTER_FILE" ] && LAST_SAVED=$(cat "$COUNTER_FILE" 2>/dev/null || echo 0)

LAST_DL=$(ls -d /sdcard/Download/InfiGuard/InfiGuard-v1.0.0.* 2>/dev/null | sed -E 's/.*\.([0-9]+)$/\1/' | sort -n | tail -n1 || echo 0)
[ -z "$LAST_DL" ] && LAST_DL=0

CUR_VER=$(grep -m1 'versionName' app/build.gradle.kts | sed -E 's/.*"([^"]+)".*/\1/')
BASE_VER=$(echo "$CUR_VER" | awk -F. '{print $1"."$2"."$3}')
GRADLE_LAST=$(echo "$CUR_VER" | awk -F. '{if (NF>=4) print $4; else print 0}')

MAX_NUM=$LAST_SAVED
[ "$LAST_DL" -gt "$MAX_NUM" ] && MAX_NUM=$LAST_DL
[ "$GRADLE_LAST" -gt "$MAX_NUM" ] && MAX_NUM=$GRADLE_LAST

NEXT_NUM=$((MAX_NUM + 1))
VERSION_NAME="${BASE_VER}.${NEXT_NUM}"
NEXT_CODE=$NEXT_NUM
echo "$NEXT_NUM" > "$COUNTER_FILE"

sed -i -E "s/versionCode = [0-9]+/versionCode = ${NEXT_CODE}/" app/build.gradle.kts
sed -i -E "s/versionName = \"[^\"]+\"/versionName = \"${VERSION_NAME}\"/" app/build.gradle.kts

BUNDLE_NAME="InfiGuard-v${VERSION_NAME}"
SAVE_DIR="/sdcard/Download/InfiGuard/${BUNDLE_NAME}"
mkdir -p "$SAVE_DIR"

echo ">>> Pushing $BUNDLE_NAME (code $NEXT_CODE) to GitHub ($REPO_SLUG)..."
git add -A
git commit -m "Build ${BUNDLE_NAME}" --allow-empty
git push -u origin main --force

echo ">>> Triggering GitHub Actions workflow..."
curl -sS -X POST \
  -H "Authorization: Bearer $TOKEN" \
  -H "Accept: application/vnd.github+json" \
  "https://api.github.com/repos/${REPO_SLUG}/actions/workflows/android-release.yml/dispatches" \
  -d '{"ref":"main"}'

sleep 6

RUN_ID=$(curl -sS -H "Authorization: Bearer $TOKEN" \
  "https://api.github.com/repos/${REPO_SLUG}/actions/runs?per_page=1" | jq -r '.workflow_runs[0].id')

echo ">>> Monitoring GitHub Run ID: $RUN_ID"
while true; do
  RUN_JSON=$(curl -sS -H "Authorization: Bearer $TOKEN" \
    "https://api.github.com/repos/${REPO_SLUG}/actions/runs/${RUN_ID}")
  STATUS=$(echo "$RUN_JSON" | jq -r '.status')
  CONCLUSION=$(echo "$RUN_JSON" | jq -r '.conclusion')
  echo "    Status: $STATUS ($CONCLUSION)"
  if [ "$STATUS" = "completed" ]; then
    break
  fi
  sleep 12
done

if [ "$CONCLUSION" != "success" ]; then
  LOG_ZIP="${SAVE_DIR}/build_fail_${RUN_ID}.zip"
  LOG_TXT="${SAVE_DIR}/build_fail_${RUN_ID}.log"
  echo ">>> Build FAILED! Downloading error logs to $LOG_TXT ..."
  curl -sSL -H "Authorization: Bearer $TOKEN" \
    "https://api.github.com/repos/${REPO_SLUG}/actions/runs/${RUN_ID}/logs" -o "$LOG_ZIP"
  unzip -p "$LOG_ZIP" > "$LOG_TXT" || true
  rm -f "$LOG_ZIP"
  echo ">>> Share this log file to fix the build: $LOG_TXT"
  exit 1
fi

echo ">>> Build SUCCEEDED! Downloading signed APK, AAB, and ZIP to $SAVE_DIR ..."
ARTIFACTS_URL=$(curl -sS -H "Authorization: Bearer $TOKEN" \
  "https://api.github.com/repos/${REPO_SLUG}/actions/runs/${RUN_ID}/artifacts" | jq -r '.artifacts[0].archive_download_url')

TMP_ART="${SAVE_DIR}/${BUNDLE_NAME}_gh_artifact.zip"
curl -sSL -H "Authorization: Bearer $TOKEN" "$ARTIFACTS_URL" -o "$TMP_ART"
unzip -o "$TMP_ART" -d "$SAVE_DIR"
rm -f "$TMP_ART"

echo ">>> Done! Files saved in: $SAVE_DIR"
ls -lh "$SAVE_DIR"
