# Matheus signed release APK

This workflow builds `app-release.apk` only after Android unit tests pass, requires the repository Actions secrets below, verifies the APK signature with Android `apksigner`, and uploads the APK together with its SHA-256, source commit, and signing-certificate report.

## One-time keystore creation in Termux

Install the JDK tools if needed:

```bash
pkg update -y
pkg install openjdk-17 coreutils gh -y
```

Create the keystore outside the Git repository. `keytool` prompts for the keystore password and key password; do not put either password in a command or commit the keystore:

```bash
mkdir -p "$HOME/.matheus-signing"
chmod 700 "$HOME/.matheus-signing"
umask 077
keytool -genkeypair -v \
  -keystore "$HOME/.matheus-signing/matheus-release.jks" \
  -storetype JKS \
  -alias matheus-release \
  -keyalg RSA -keysize 3072 -validity 10000 \
  -dname "CN=Matheus App, O=Matheus, C=IQ"
```

Keep at least two secure offline backups of this keystore and its passwords. Future updates to the same Android application ID must use the same signing identity. Losing the keystore can prevent updating installations signed with it.

## Add repository Actions secrets from Termux

Authenticate with GitHub CLI and select the repository:

```bash
gh auth status
cd "$HOME/Matheus"
gh secret set MATHEUS_RELEASE_KEYSTORE_BASE64 < <(base64 "$HOME/.matheus-signing/matheus-release.jks" | tr -d '\n')
```

Set the passwords without echoing them or placing them in shell history:

```bash
read -r -s -p "Keystore password: " STORE_PASS; printf '\n'
printf '%s' "$STORE_PASS" | gh secret set MATHEUS_RELEASE_STORE_PASSWORD
unset STORE_PASS

read -r -s -p "Key password: " KEY_PASS; printf '\n'
printf '%s' "$KEY_PASS" | gh secret set MATHEUS_RELEASE_KEY_PASSWORD
unset KEY_PASS

printf '%s' 'matheus-release' | gh secret set MATHEUS_RELEASE_KEY_ALIAS
```

Required secret names:

- `MATHEUS_RELEASE_KEYSTORE_BASE64`
- `MATHEUS_RELEASE_STORE_PASSWORD`
- `MATHEUS_RELEASE_KEY_ALIAS`
- `MATHEUS_RELEASE_KEY_PASSWORD`

Never paste the keystore or any password into chat, commit them, or store them in the repository.

## Run the signed release workflow

After this change is merged into `main` and the four Actions secrets are configured:

```bash
gh workflow run android-release.yml --ref main -f confirm_release=BUILD_SIGNED_RELEASE
sleep 4
gh run list --workflow android-release.yml --branch main --limit 3
```

Then watch the returned run ID:

```bash
gh run watch RUN_ID --exit-status
```

Download the verified artifact:

```bash
mkdir -p "$HOME/Matheus-signed-release"
gh run download RUN_ID --dir "$HOME/Matheus-signed-release"
find "$HOME/Matheus-signed-release" -maxdepth 6 -type f -print
```

The workflow is manual-only. It does not publish to Google Play or create a GitHub Release.
