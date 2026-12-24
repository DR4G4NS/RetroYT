# Jam and Android 17 local network access

RetroYT currently targets API 36. Android 17 retains implicit local network access
for that target through `INTERNET`; do not request `ACCESS_LOCAL_NETWORK` early.

Before changing the target to 37, update Jam in the same change:

1. Declare `android.permission.ACCESS_LOCAL_NETWORK` and check it before host,
   join, and nearby discovery. Request it from `JamSheet`, before calling
   `JamRepository.host/join/joinNearby` or `JamDiscoveryViewModel.start`.
2. Keep denial on the setup screen with an explanation and explicit retry.
   Check revocation again at service and discovery entry points, and stop sockets,
   NSD listeners and multicast locks when access is revoked.
3. Test host and guest on Android 17 with permission granted, denied, revoked,
   Wi-Fi loss/reconnection and foreground/background transitions. Direct peer TCP
   and the host listening socket both require the permission; an NSD picker alone
   does not authorize Jam's general peer protocol.
4. Keep the permission flow gated on both device API and target API >= 37, and
   retain the current behavior on earlier devices and target versions.

Jam protocol v3 sends audible playback, buffering, and play intent separately.
Both participants need a v3-capable build. Older versions fail closed instead of
misinterpreting the additional state fields.

Reference: [Android local network permission](https://developer.android.com/privacy-and-security/local-network-permission),
reviewed 10 November 2026.
