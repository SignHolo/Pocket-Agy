#!/usr/bin/env bash
set -euo pipefail

# Reusable Android APK compile script for Google Colab (and Ubuntu/Debian Linux).
#
# Environment overrides:
#   REPO_URL        Git repository URL (default: https://github.com/SignHolo/Pocket-Agy.git)
#   BRANCH          Git branch/tag/commit (default: main)
#   WORK_DIR        Working directory for repo checkout (default: /content/Pocket-Agy)
#   ANDROID_SUBDIR  Subdirectory containing Android Gradle project (default: android)
#   BUILD_TYPE      debug | release | both (default: debug)
#   RUN_TESTS       1 to run testDebugUnitTest, 0 to skip (default: 0)
#   CLEAN_BUILD     1 to run clean before building (default: 0)
#   USE_GDRIVE      1 to cache SDK/Gradle/APKs in CACHE_ROOT (default: 0)
#   CACHE_ROOT      Persistent cache root (default: /content/drive/MyDrive/PocketAgy-BuildCache)
#   LOCAL_ARCHIVE   Optional path to a .zip/.tar.gz of local android/ sources
#   OUT_DIR         Where compiled APKs are copied (default: /content/apks)
#   GRADLE_JVMARGS  JVM heap/options for Gradle (default: -Xmx4096m -Dfile.encoding=UTF-8)
#   GITHUB_TOKEN    Optional PAT for private repos (never logged)

REPO_URL="${REPO_URL:-https://github.com/SignHolo/Pocket-Agy.git}"
BRANCH="${BRANCH:-main}"
WORK_DIR="${WORK_DIR:-/content/Pocket-Agy}"
ANDROID_SUBDIR="${ANDROID_SUBDIR:-android}"
BUILD_TYPE="${BUILD_TYPE:-debug}"
RUN_TESTS="${RUN_TESTS:-0}"
CLEAN_BUILD="${CLEAN_BUILD:-0}"
USE_GDRIVE="${USE_GDRIVE:-0}"
CACHE_ROOT="${CACHE_ROOT:-/content/drive/MyDrive/PocketAgy-BuildCache}"
LOCAL_ARCHIVE="${LOCAL_ARCHIVE:-}"
OUT_DIR="${OUT_DIR:-/content/apks}"
GRADLE_JVMARGS="${GRADLE_JVMARGS:--Xmx4096m -Dfile.encoding=UTF-8}"

# Matches .github/workflows/android-apk.yml and android/app/build.gradle.kts
JAVA_VERSION="17"
COMPILE_SDK="35"
BUILD_TOOLS="35.0.0"
GRADLE_VERSION="8.11.1"
CMDLINE_TOOLS_URL="https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip"

t_start="$(date +%s)"
step() { echo ""; echo "==> [$(($(date +%s) - t_start))s] $*"; }

if [[ "$USE_GDRIVE" == "1" && -d "/content/drive/MyDrive" ]]; then
  mkdir -p "$CACHE_ROOT/android-sdk" "$CACHE_ROOT/gradle-home" "$CACHE_ROOT/apks"
  export ANDROID_SDK_ROOT="$CACHE_ROOT/android-sdk"
  export GRADLE_USER_HOME="$CACHE_ROOT/gradle-home"
  APK_ARCHIVE_DIR="$CACHE_ROOT/apks"
  step "Using persistent Google Drive cache: $CACHE_ROOT"
else
  export ANDROID_SDK_ROOT="/content/android-sdk"
  export GRADLE_USER_HOME="/root/.gradle"
  APK_ARCHIVE_DIR=""
  mkdir -p "$ANDROID_SDK_ROOT" "$GRADLE_USER_HOME"
  step "Using ephemeral local cache: $ANDROID_SDK_ROOT"
fi
export ANDROID_HOME="$ANDROID_SDK_ROOT"
mkdir -p "$OUT_DIR"

# 1. JDK 17
if ! java -version 2>&1 | grep -q "version \"${JAVA_VERSION}"; then
  step "Installing OpenJDK ${JAVA_VERSION}..."
  apt-get -qq update
  apt-get -qq install -y --no-install-recommends "openjdk-${JAVA_VERSION}-jdk-headless" unzip zip curl git > /dev/null
else
  step "JDK ${JAVA_VERSION} already installed."
fi
export JAVA_HOME="/usr/lib/jvm/java-${JAVA_VERSION}-openjdk-amd64"
export PATH="$JAVA_HOME/bin:$ANDROID_SDK_ROOT/cmdline-tools/latest/bin:$ANDROID_SDK_ROOT/platform-tools:$PATH"

# 2. Android SDK (cached if Google Drive is enabled)
if [[ ! -f "$ANDROID_SDK_ROOT/cmdline-tools/latest/bin/sdkmanager" ]]; then
  step "Downloading Android cmdline-tools..."
  mkdir -p "$ANDROID_SDK_ROOT/cmdline-tools"
  tmp_zip="$(mktemp /tmp/cmdline-tools-XXXXXX.zip)"
  curl -fsSL "$CMDLINE_TOOLS_URL" -o "$tmp_zip"
  tmp_dir="$(mktemp -d /tmp/cmdline-extract-XXXXXX)"
  unzip -q "$tmp_zip" -d "$tmp_dir"
  rm -rf "$ANDROID_SDK_ROOT/cmdline-tools/latest"
  mv "$tmp_dir/cmdline-tools" "$ANDROID_SDK_ROOT/cmdline-tools/latest"
  rm -rf "$tmp_zip" "$tmp_dir"
else
  step "Android cmdline-tools found in cache."
fi

if [[ ! -d "$ANDROID_SDK_ROOT/platforms/android-${COMPILE_SDK}" || ! -d "$ANDROID_SDK_ROOT/build-tools/${BUILD_TOOLS}" ]]; then
  step "Installing Android SDK platform-${COMPILE_SDK} & build-tools;${BUILD_TOOLS}..."
  yes | sdkmanager --licenses > /dev/null 2>&1 || true
  sdkmanager "platform-tools" "platforms;android-${COMPILE_SDK}" "build-tools;${BUILD_TOOLS}"
else
  step "Android SDK platform-${COMPILE_SDK} & build-tools;${BUILD_TOOLS} found in cache."
fi

# 3. Source code sync
SHORT_SHA="local"
if [[ -n "$LOCAL_ARCHIVE" ]]; then
  step "Extracting local source archive: $LOCAL_ARCHIVE"
  rm -rf "$WORK_DIR"
  mkdir -p "$WORK_DIR"
  if [[ "$LOCAL_ARCHIVE" == *.zip ]]; then
    unzip -q "$LOCAL_ARCHIVE" -d "$WORK_DIR"
  else
    tar -xf "$LOCAL_ARCHIVE" -C "$WORK_DIR"
  fi
  if [[ -d "$WORK_DIR/$ANDROID_SUBDIR" ]]; then
    PROJECT_DIR="$WORK_DIR/$ANDROID_SUBDIR"
  elif [[ -f "$WORK_DIR/settings.gradle.kts" ]]; then
    PROJECT_DIR="$WORK_DIR"
  else
    echo "ERROR: Could not find settings.gradle.kts in $LOCAL_ARCHIVE" >&2
    exit 1
  fi
else
  CLONE_URL="$REPO_URL"
  if [[ -n "${GITHUB_TOKEN:-}" && "$REPO_URL" == https://github.com/* ]]; then
    CLONE_URL="https://x-access-token:${GITHUB_TOKEN}@${REPO_URL#https://}"
  fi
  if [[ -d "$WORK_DIR/.git" ]]; then
    step "Updating existing repo ($BRANCH)..."
    git -C "$WORK_DIR" remote set-url origin "$CLONE_URL"
    git -C "$WORK_DIR" fetch --depth 1 origin "$BRANCH"
    git -C "$WORK_DIR" checkout -f FETCH_HEAD
  else
    step "Cloning $REPO_URL ($BRANCH)..."
    git clone --depth 1 --branch "$BRANCH" "$CLONE_URL" "$WORK_DIR"
  fi
  # Reset remote URL so token is never left in .git/config
  git -C "$WORK_DIR" remote set-url origin "$REPO_URL"
  SHORT_SHA="$(git -C "$WORK_DIR" rev-parse --short HEAD)"
  PROJECT_DIR="$WORK_DIR/$ANDROID_SUBDIR"
fi

# 4. Write local.properties (never committed)
echo "sdk.dir=$ANDROID_SDK_ROOT" > "$PROJECT_DIR/local.properties"

# 5. Resolve Gradle runner (prefer wrapper if jar exists, else cached Gradle dist)
if [[ -f "$PROJECT_DIR/gradlew" && -f "$PROJECT_DIR/gradle/wrapper/gradle-wrapper.jar" ]]; then
  chmod +x "$PROJECT_DIR/gradlew"
  GRADLE_CMD="./gradlew"
  step "Using project Gradle wrapper."
else
  GRADLE_DIST_DIR="${GRADLE_USER_HOME}/pocketagy-gradle-${GRADLE_VERSION}"
  if [[ ! -x "$GRADLE_DIST_DIR/bin/gradle" ]]; then
    step "Installing Gradle ${GRADLE_VERSION}..."
    mkdir -p "$GRADLE_USER_HOME"
    tmp_g="$(mktemp /tmp/gradle-XXXXXX.zip)"
    curl -fsSL "https://services.gradle.org/distributions/gradle-${GRADLE_VERSION}-bin.zip" -o "$tmp_g"
    unzip -q "$tmp_g" -d "$GRADLE_USER_HOME"
    rm -rf "$GRADLE_DIST_DIR"
    mv "$GRADLE_USER_HOME/gradle-${GRADLE_VERSION}" "$GRADLE_DIST_DIR"
    rm -f "$tmp_g"
  else
    step "Using cached Gradle ${GRADLE_VERSION}."
  fi
  GRADLE_CMD="$GRADLE_DIST_DIR/bin/gradle"
fi

# 6. Assemble tasks
TASKS=()
[[ "$CLEAN_BUILD" == "1" ]] && TASKS+=("clean")
[[ "$RUN_TESTS" == "1" ]] && TASKS+=("testDebugUnitTest")
case "$BUILD_TYPE" in
  debug)   TASKS+=("assembleDebug") ;;
  release) TASKS+=("assembleRelease") ;;
  both)    TASKS+=("assembleDebug" "assembleRelease") ;;
  *) echo "ERROR: Invalid BUILD_TYPE='$BUILD_TYPE' (use debug|release|both)" >&2; exit 1 ;;
esac

step "Running Gradle tasks: ${TASKS[*]}"
(
  cd "$PROJECT_DIR"
  "$GRADLE_CMD" "${TASKS[@]}" \
    --parallel \
    --build-cache \
    -Dorg.gradle.jvmargs="$GRADLE_JVMARGS"
)

# 7. Collect APKs
TIMESTAMP="$(date +%Y%m%d-%H%M%S)"
FOUND=0
while IFS= read -r -d '' apk; do
  FOUND=1
  base="$(basename "$apk")"
  out_name="PocketAgy-${SHORT_SHA}-${TIMESTAMP}-${base}"
  cp -f "$apk" "$OUT_DIR/$out_name"
  size_mb="$(du -h "$OUT_DIR/$out_name" | cut -f1)"
  echo "  -> $OUT_DIR/$out_name ($size_mb)"
  if [[ -n "$APK_ARCHIVE_DIR" ]]; then
    cp -f "$apk" "$APK_ARCHIVE_DIR/$out_name"
    echo "  -> (Drive) $APK_ARCHIVE_DIR/$out_name"
  fi
done < <(find "$PROJECT_DIR/app/build/outputs/apk" -name "*.apk" -print0 2>/dev/null)

if [[ "$FOUND" -eq 0 ]]; then
  echo "ERROR: No APK files were produced." >&2
  exit 1
fi

step "Done!"
