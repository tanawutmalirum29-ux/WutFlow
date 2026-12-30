# WP model update channel

Independent from Hay Day WF AI. Official APK 0.13.0+ (code 52+) checks `latest-v1.json`, then downloads exactly the signed `releases/<version>/manifest.json`, `manifest.sig`, and `model.json` for an explicitly selected version. No APK installation, login, or external code is needed for a compatible update.

The initial channel is the built-in model 1.0.0. The dedicated GitHub Actions workflow publishes/signs the baseline after the change is merged. Submit a new immutable candidate by updating `tools/wp-release-request.json` with reviewed coefficients and a newer version. It signs with the existing AI v3 key only. No key material is stored here. The APK validates the signed game/schema/version/minimum code, exact length and SHA-256, supported coefficient ranges, and held-out simulation quality before making a transactional change. A model may be rejected on a device whose locally learned model already performs better. The locally learned version and official-channel version are separate. Explicit rollback restores the previous active model.

The signed channel contains numeric physics coefficients only. The Android app includes a separate, user-triggered practice control. See the [optical bar calibration and evidence](power-v1.md).
