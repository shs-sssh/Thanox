# Fixed release signing

The CI workflow creates an installable release APK only when all four GitHub Actions repository secrets are configured:

- `ANDROID_KEYSTORE_BASE64`: Base64-encoded JKS keystore
- `ANDROID_KEYSTORE_PASSWORD`: keystore password
- `ANDROID_KEY_ALIAS`: signing key alias
- `ANDROID_KEY_PASSWORD`: signing key password

Keep the keystore and passwords private. Never commit the keystore or passwords to this repository.

The debug APK is for testing only and is signed with an ephemeral CI debug certificate. Use the `thanox-11-functions-release-signed-*` artifact for installation and updates.

The release application ID is `com.shellsin.applistvisibility`; keep using the same keystore for every future release or Android will reject in-place updates.
