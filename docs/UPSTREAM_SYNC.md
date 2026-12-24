# Retro Music Player integration

Reviewed on 2026-11-10 against
[RetroMusicPlayer/RetroMusicPlayer](https://github.com/RetroMusicPlayer/RetroMusicPlayer).

- Previous reviewed upstream base: `a7d4d05b548ac1eec4ec8f28cecb45621cf4bf2c`.
- Reviewed upstream tip: `a99a49421e4020f604615f89518e1c1bbc32b82f`.
- Scope: all seven commits between those revisions. Changes are adapted into
  RetroYT rather than replacing its existing playback, artwork or Liquid Glass code.

| Upstream commit | Integration |
| --- | --- |
| `dcb47cf00238027f03569589b842dcfcd5349dab` — folder mini-player inset | Already present: `FoldersFragment` observes `getFabMargin()` for the normal theme and does not overwrite it on resume. Liquid Glass retains its shared content-inset handling. |
| `894876bb632fe84d4f3e26822e62dbe055ee4c9c` — close lock-screen player on unlock | Added the lifecycle-bound `ACTION_USER_PRESENT` receiver. Existing authenticated keyguard dismissal, legacy handoff and artwork-target cleanup remain intact. |
| `fcbd9e3ca419ddc82443b3ca8619582ec31dd97f` — remove every deleted song occurrence | Bulk removal now removes every matching occurrence from both playing and original queues. Device-file deletion uses that bulk path; removing one queue row still removes only that occurrence. |
| `dcde0cc2be5ef9d48412b19d0aaa026af9e59f58` — slash in artist names | `/` splits artists only when surrounded by whitespace, preserving names such as AC/DC and K/DA. |
| `b97dbdb00927179ad5a1b1e24067a4db7c430200` — optional Songs auto-scroll | Added the setting and scroll only when the playing song changes and is present in the list. RetroYT defaults to **off**, preserving the validated no-jump behavior and payload-only artwork updates. English and Spanish labels are provided. |
| `61559a599e7150ea84ba734881e4ff838f84ebc3` — Chinese delete-dialog placeholder | Already present: `values-zh-rCN/strings.xml` uses the ASCII `%1$s` format placeholder. |
| `a99a49421e4020f604615f89518e1c1bbc32b82f` — disabled lock-screen setting | `LockScreenActivity.onStart()` closes the activity when the feature is disabled. |

The synchronization does not update dependency versions or the target SDK: the
reviewed upstream range contains no such changes. Focused artist-separator
regressions cover names containing slashes and existing collaboration separators.
Build and device-validation results for this delivery belong in the release
validation record; this file records provenance and adaptations, not unrun checks.
