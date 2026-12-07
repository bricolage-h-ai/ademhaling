# Signing key (encrypted)

`breathspace.p12.enc` is the fixed signing key for the Breathspace Android apps (main and UA),
encrypted with AES-256 (openssl, pbkdf2, 200000 iterations). Without the password it is useless.

The password lives only in the GitHub secret `BS_KS_PASS` (and with Jelle).
With the secret set, the build signs with this key, so a new APK installs over the old one.
Without it, the build falls back to a temporary test key.

Certificate: CN=Breathspace, O=Bricolage AI
SHA-256: B2:15:8D:D6:04:88:36:09:03:6F:8E:F4:0B:AE:03:26:D9:35:B6:9A:57:19:90:C2:C3:D9:17:0C:D3:CB:D3:26
