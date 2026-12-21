#!/data/data/com.termux/files/usr/bin/bash
# One-time, local-only migration into the debuggable Buddy internal candidate.
# Never prints or writes either secret to shared storage, logs, or command arguments.
set -euo pipefail
umask 077

NEW_PACKAGE="${NEW_PACKAGE:-app.buddy.assistant.internal}"
ENV_FILE="${CONTROL_PLANE_ENV_FILE:-$HOME/.config/termux-bridge/runtime.env}"

command -v adb >/dev/null 2>&1 || { echo "adb is required in Termux"; exit 1; }
adb get-state >/dev/null 2>&1 || { echo "ADB device is not connected"; exit 1; }
adb shell pm path "$NEW_PACKAGE" >/dev/null 2>&1 || { echo "New Buddy candidate is not installed"; exit 1; }
adb shell run-as "$NEW_PACKAGE" true >/dev/null 2>&1 || {
  echo "New Buddy candidate must be a debuggable build for private migration"; exit 1;
}
if adb shell pidof "$NEW_PACKAGE" >/dev/null 2>&1; then
  echo "Close the new Buddy candidate before running migration"; exit 1
fi

# Run a fixed, locally-authored shell snippet inside an app's private sandbox.
# adb shell joins remote command arguments; keep the outer command quoted so
# Android's /system/bin/sh receives the intended inner single-quoted script.
# Callers must pass only fixed snippets without single quotes.
run_as_shell() {
  local package="$1"
  local command="$2"
  if [[ ! "$package" =~ ^[A-Za-z0-9_]+(\.[A-Za-z0-9_]+)+$ ]]; then
    echo "Invalid Android package name for private migration" >&2
    return 1
  fi
  if [[ "$command" == *"'"* ]]; then
    echo "Unsupported quote in private migration command" >&2
    return 1
  fi
  adb shell "run-as '$package' sh -c '$command'"
}

# Stage the existing control-plane key directly into the new app's private files.
# The file is imported into Android Keystore by RuntimeSettingsActivity and deleted.
# The documented Buddy Control Plane key source is ~/.config/termux-bridge/runtime.env.
# The separate ~/.config/rea-tunnel/runtime.env belongs to the REA runtime and must not be substituted.
control_key="${CONTROL_PLANE_API_KEY:-}"
if [ -z "$control_key" ] && [ -f "$ENV_FILE" ]; then
  if ! control_key="$(bash -c 'set -a; . "$1" >/dev/null 2>&1 || exit $?; set +a; printf "%s" "${CONTROL_PLANE_API_KEY:-}"' _ "$ENV_FILE")"; then
    echo "Could not load CONTROL_PLANE_API_KEY from the configured private runtime.env"
    exit 1
  fi
fi
if [ -n "$control_key" ]; then
  if [ "${#control_key}" -lt 20 ] || [[ "$control_key" == *$'\n'* ]] || [[ "$control_key" == *$'\r'* ]]; then
    unset control_key
    echo "Existing control-plane key was not staged: source format needs review"
    exit 1
  fi
  printf '%s' "$control_key" | run_as_shell "$NEW_PACKAGE" \
    'mkdir -p files/runtime-import && cat > files/runtime-import/control-plane-key.tmp && chmod 600 files/runtime-import/control-plane-key.tmp && mv files/runtime-import/control-plane-key.tmp files/runtime-import/control-plane-key'
  unset control_key
  echo "CONTROL_PLANE_API_KEY staged privately (value withheld)"
else
  echo "CONTROL_PLANE_API_KEY not found in the current shell or configured runtime.env"
fi

# Copy only the existing Buddy MCP token from the old app's SharedPreferences.
# No old-app files are modified, and the token never appears in terminal output.
if [ -n "${OLD_PACKAGE:-}" ]; then
  candidates=("$OLD_PACKAGE")
else
  candidates=(
    "app.buddy.myai.gt.test224"
    "app.buddy.myai.gt"
    "app.buddy.myai.gt.test220"
    "app.buddy.myai.gt.test227"
  )
fi

old_package=""
old_prefs=""
for candidate in "${candidates[@]}"; do
  if adb shell pm path "$candidate" >/dev/null 2>&1 \
      && adb shell run-as "$candidate" true >/dev/null 2>&1; then
    if old_prefs="$(adb shell run-as "$candidate" cat shared_prefs/buddy.xml 2>/dev/null)"; then
      if printf '%s' "$old_prefs" | grep -q '<string name="token">'; then
        old_package="$candidate"
        break
      fi
    fi
  fi
done

if [ -z "$old_package" ]; then
  echo "Existing Buddy MCP token not migrated: no readable debuggable legacy package found"
  echo "No token value was displayed or changed."
else
  token="$(printf '%s' "$old_prefs" | sed -n 's/.*<string name="token">\([^<]*\)<\/string>.*/\1/p' | head -n 1)"
  if [ -z "$token" ]; then
    unset old_prefs
    echo "Existing Buddy MCP token not migrated: token entry was not parseable"
    exit 1
  fi

  new_prefs="$(run_as_shell "$NEW_PACKAGE" 'cat shared_prefs/buddy.xml 2>/dev/null || true' 2>/dev/null || true)"
  if [ -z "$new_prefs" ]; then
    new_prefs="<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map></map>"
  fi
  if printf '%s' "$new_prefs" | grep -q '<string name="token">'; then
    new_prefs="$(printf '%s' "$new_prefs" | sed "s#<string name=\"token\">[^<]*</string>#<string name=\"token\">$token</string>#")"
  else
    new_prefs="$(printf '%s' "$new_prefs" | sed "s#</map>#<string name=\"token\">$token</string></map>#")"
  fi

  extract_bool() {
    printf '%s' "$old_prefs" | sed -n "s#.*<boolean name=\"$1\" value=\"\\(true\\|false\\)\"[[:space:]]*/>.*#\\1#p" | head -n 1
  }
  set_bool() {
    local key="$1" value="$2"
    [ "$value" = "true" ] || [ "$value" = "false" ] || return 0
    if printf '%s' "$new_prefs" | grep -q "<boolean name=\"$key\""; then
      new_prefs="$(printf '%s' "$new_prefs" | sed "s#<boolean name=\"$key\" value=\"[^\"]*\"[[:space:]]*/>#<boolean name=\"$key\" value=\"$value\" />#")"
    else
      new_prefs="$(printf '%s' "$new_prefs" | sed "s#</map>#<boolean name=\"$key\" value=\"$value\" /></map>#")"
    fi
  }

  migrated_prefs=""
  for key in bg_shell bg_shell_ask dev bg_default; do
    value="$(extract_bool "$key")"
    if [ -n "$value" ]; then
      set_bool "$key" "$value"
      migrated_prefs="$migrated_prefs $key"
    fi
  done

  printf '%s' "$new_prefs" | run_as_shell "$NEW_PACKAGE" \
    'mkdir -p shared_prefs && cat > shared_prefs/buddy.xml.tmp && chmod 600 shared_prefs/buddy.xml.tmp && mv shared_prefs/buddy.xml.tmp shared_prefs/buddy.xml'

  verify_prefs="$(adb shell run-as "$NEW_PACKAGE" cat shared_prefs/buddy.xml 2>/dev/null)"
  verify_token="$(printf '%s' "$verify_prefs" | sed -n 's/.*<string name="token">\([^<]*\)<\/string>.*/\1/p' | head -n 1)"
  if [ "$verify_token" != "$token" ]; then
    unset token old_prefs new_prefs verify_prefs verify_token
    echo "Buddy MCP token migration verification failed"
    exit 1
  fi
  for key in bg_shell bg_shell_ask dev bg_default; do
    expected="$(extract_bool "$key")"
    if [ -n "$expected" ]; then
      actual="$(printf '%s' "$verify_prefs" | sed -n "s#.*<boolean name=\"$key\" value=\"\\(true\\|false\\)\"[[:space:]]*/>.*#\\1#p" | head -n 1)"
      if [ "$actual" != "$expected" ]; then
        unset token old_prefs new_prefs verify_prefs verify_token expected actual
        echo "Buddy preference migration verification failed for $key"
        exit 1
      fi
    fi
  done
  unset token old_prefs new_prefs verify_prefs verify_token expected actual
  echo "Buddy MCP token and safe working preferences migrated from $old_package (secrets withheld):$migrated_prefs"
  echo "Background ADB pairing state and helper token were intentionally not copied; the new package must verify its own pairing."
fi

echo "Migration staging complete. Open Buddy Runtime Settings to import the private control-plane key."
