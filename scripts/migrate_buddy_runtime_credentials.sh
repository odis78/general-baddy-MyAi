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

# Stage the existing control-plane key directly into the new app's private files.
# The file is imported into Android Keystore by RuntimeSettingsActivity and deleted.
control_key="${CONTROL_PLANE_API_KEY:-}"
if [ -z "$control_key" ] && [ -f "$ENV_FILE" ]; then
  key_line="$(grep -E '^[[:space:]]*(export[[:space:]]+)?CONTROL_PLANE_API_KEY[[:space:]]*=' "$ENV_FILE" | tail -n 1 || true)"
  if [ -n "$key_line" ]; then
    control_key="${key_line#*=}"
    control_key="${control_key%$'\r'}"
    control_key="${control_key#"${control_key%%[![:space:]]*}"}"
    control_key="${control_key%"${control_key##*[![:space:]]}"}"
    if [[ "$control_key" == \"*\" ]]; then
      control_key="${control_key:1:${#control_key}-2}"
    elif [[ "$control_key" == \'*\' ]]; then
      control_key="${control_key:1:${#control_key}-2}"
    fi
    unset key_line
  fi
fi

if [ -n "$control_key" ]; then
  if [ "${#control_key}" -lt 20 ] || [[ "$control_key" == *$'\n'* ]] || [[ "$control_key" == *$'\r'* ]]; then
    unset control_key
    echo "Existing control-plane key was not staged: source format needs review"
    exit 1
  fi
  printf '%s' "$control_key" | adb shell run-as "$NEW_PACKAGE" sh -c \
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
    if old_prefs="$(adb shell run-as "$candidate" cat shared_prefs/prefs.xml 2>/dev/null)"; then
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

  new_prefs="$(adb shell run-as "$NEW_PACKAGE" sh -c 'cat shared_prefs/prefs.xml 2>/dev/null || true' 2>/dev/null || true)"
  if [ -z "$new_prefs" ]; then
    new_prefs="<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map></map>"
  fi
  if printf '%s' "$new_prefs" | grep -q '<string name="token">'; then
    new_prefs="$(printf '%s' "$new_prefs" | sed "s#<string name=\"token\">[^<]*</string>#<string name=\"token\">$token</string>#")"
  else
    new_prefs="$(printf '%s' "$new_prefs" | sed "s#</map>#<string name=\"token\">$token</string></map>#")"
  fi

  printf '%s' "$new_prefs" | adb shell run-as "$NEW_PACKAGE" sh -c \
    'mkdir -p shared_prefs && cat > shared_prefs/prefs.xml.tmp && chmod 600 shared_prefs/prefs.xml.tmp && mv shared_prefs/prefs.xml.tmp shared_prefs/prefs.xml'

  verify_prefs="$(adb shell run-as "$NEW_PACKAGE" cat shared_prefs/prefs.xml 2>/dev/null)"
  verify_token="$(printf '%s' "$verify_prefs" | sed -n 's/.*<string name="token">\([^<]*\)<\/string>.*/\1/p' | head -n 1)"
  if [ "$verify_token" != "$token" ]; then
    unset token old_prefs new_prefs verify_prefs verify_token
    echo "Buddy MCP token migration verification failed"
    exit 1
  fi
  unset token old_prefs new_prefs verify_prefs verify_token
  echo "Buddy MCP token migrated from $old_package (value withheld)"
fi

echo "Migration staging complete. Open Buddy Runtime Settings to import the private control-plane key."
