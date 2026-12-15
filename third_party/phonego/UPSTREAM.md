# PhoneGo — what is included here

Upstream: **https://github.com/HKUDS/PhoneGo**
Commit: `613019fc479503365159bd98992ef32ee32eae57`
Licence: **MIT** (see [LICENSE](LICENSE))

Included:

- `app_maps/*.yaml` — the eight iOS execution maps used by the app:
  `calendar`, `dianping`, `foodpanda`, `jd`, `music`, `settings`, `weibo`, `xiaohongshu`.
  Converted verbatim to JSON by `tools/yaml2json.py`; the eight resulting JSON files in
  `app/src/main/assets/maps/` are deep-equal to the shipped maps.
- `android_settings.reference.yaml` — PhoneGo's Android Settings map
  (`android-app/app/src/main/assets/maps/settings.yaml`). It is a **reference only**:
  the app ships its own four-screen `com.android.settings.json` (screens
  `screen_home`, `screen_display`, `screen_font`, …), and converting this file over it
  would replace that hand-made map. Do not include it in the default conversion.
- `README.md` — upstream readme, for attribution.

Not included: PhoneGo's agent, CLI, Android app or evaluation code. This project only
uses the map data; the phone reads its own accessibility tree at runtime.

Map fields kept by the converter: `package`, `app`, screen `id`, element `text`,
`aliases`, `leads_to`, `semantic_type`. PhoneGo's iOS pixel centres, `found_at_scroll`,
`fixed`, `screen_macros` and `common_tasks` are dropped: this app never taps by
coordinate and reads live screen labels instead.
