# Modifications / 修改说明

This repository is a modified version of
[pass-with-high-score/universal-installer](https://github.com/pass-with-high-score/universal-installer)
(tag `v1.14.0`, commit `f965681c7b589c28b4f0e3257d1edb63946fd21a`), licensed under **GPL-3.0-only**.
本仓库基于上游 v1.14.0 修改，继续以 **GPL-3.0-only** 许可发布，完整许可证见 `LICENSE`。

## Changes since v1.14.0 / 本次修改内容

- **1.14.1**
  - Advanced page: unified Apple-style button/switch visuals, equal-width controls, compact 46dp header with
    page exit action, hidden detail panels until selection in manage page.
  - Added built-in cartools module: own `cartools` SharedPreferences, local media key dispatch (AudioManager),
    local 188/189 key injection with debounce, and local device status reporting.
  - Added cloud WebAPI (`webapi/`): authentication, feature permissions, cloud configuration for features
    6/7/9, outside-temperature link, app version check/update download; control endpoints return action
    descriptors executed locally by the APK (no ADB on server).
  - Added server-side login switch (`login_required` / `/api/auth/policy`): when off, the advanced page skips
    login UI and opens directly into the feature area.
- TV app (`:tv` module): adaptive multi-resolution UI — keeps the original 10-foot side-rail layout when
  window width >= 720dp, and switches to a compact layout (bottom navigation pill, stacked panels,
  fluid widths) for portrait / narrow screens.
- Launcher entry: added `CATEGORY_LAUNCHER` (alongside `LEANBACK_LAUNCHER`) and made the leanback
  feature optional so the TV build also shows up and runs on phones / tablets / emulators.
- Branding & localization (as previously patched into the released APK):
  app name "通用安装", custom orange download-arrow launcher icon / in-app logo / TV banner,
  TV wording changed to "设备" across all languages, Chinese `upload_page.html` and `/upload` response.
- Settings -> Project card: removed the QR code / scan hint and replaced with QQ contact text.
- Build wrapper uses a Gradle distribution mirror for users in mainland China.
