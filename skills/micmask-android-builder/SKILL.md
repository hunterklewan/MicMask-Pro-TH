---
name: micmask-android-builder
description: >-
  Build, rebase, translate, and maintain the Thai MicMask Pro fork on Android/Termux.
  Use whenever working on MicMask / MicMask-Pro-TH: rebasing onto Taocrypt/MicMask
  latest main, merging i18n keys, adding per-voice settings, improving the floating
  panel, importing RVC voices through MCP, building signed APKs on Kaggle,
  publishing GitHub releases, or diagnosing AEC/voiceprint/whisper issues.
---

# MicMask Pro TH — Build & Maintenance Runbook

## 1. Repos & devices

- Upstream: `https://github.com/Taocrypt/MicMask.git` (`origin`, default `main`)
- Thai fork: `https://github.com/hunterklewan/MicMask-Pro-TH.git`
- Old Thai translation fork: `https://github.com/hunterklewan/MicMask-Thai.git`
- Fork package: `com.taocrypt.micmask.profiles` (installs beside `com.taocrypt.micmask.test`)
- Fork spec (from `app/build.gradle.kts`): package `com.taocrypt.micmask.profiles`, namespace `com.taocrypt.micmask`, versionCode **163**, versionName **2.1.1-alpha.9-th-profiles-r3**, minSdk **26**, targetSdk **34**, compileSdk **37**, NDK **28.2.13676358**, ABI **arm64-v8a only**, AGP **9.5.0**, Kotlin **2.4.21**, signed with test keystore alias `micmask` (PKCS12, store/key password `micmasktest`). No MCP bridge in this fork.
- Keystore recovery: if `~/micmask-kaggle/micmask-test.keystore` is lost, pull the last Kaggle kernel (`/api/v1/kernels/pull/autoscreenlineman/micmask-pro-th-build`), decode the `b64decode('…')` blob, and write it back; cert SHA-256 must stay `AD:8F:F0:BA:73:2C:D3:5F:F3:F1:42:3C:00:6B:71:44:E6:5C:D5:CF:99:36:DD:F6:F9:21:E6:98:6B:60:68:63` so updates install over the old app.
- Local source: `/data/data/com.termux/files/home/micmask-profiles`
- Kaggle build scripts: `/data/data/com.termux/files/home/micmask-profiles-build/{build.sh,push.js}`
- Kaggle kernel: `autoscreenlineman/micmask-pro-th-build`
- Final APK: `/storage/emulated/0/Download/MicMask-Pro-TH.apk`
- Kaggle token: `~/.kaggle/token` (use `KAGGLE_API_TOKEN=$(cat ...)`; never hardcode)
- GitHub token: from `~/.local/share/opencode/log/opencode.log`; never commit

## 2. Version lineage

| Fork version | Upstream base | Notes |
| --- | --- | --- |
| `2.1.1-alpha.3-th-profiles` | `375ec28` | first fork, Thai + per-voice settings |
| `2.1.1-alpha.5-th-profiles` | `eb22ee8` | alpha.4 + alpha.5 features |
| `2.1.1-alpha.8-th-profiles` | `edaea53` | alpha.6/7/8 AEC + injection fixes |
| `2.1.1-alpha.9-th-profiles` | `d9f2a51` | call re-takeover, backlog warmup, temp validation, NPU hysteresis + in-app repo |
| `2.1.1-alpha.9-th-profiles-r2` | `4c73c05` | auto-clean raw zip/pth/index, Ichigo + curated 52-voice catalog |
| `2.1.1-alpha.9-th-profiles-r3` | `f0247dd` | queue repo imports (no silent drop), name voices after model id, FGS kept alive through PthConvert/IndexConvert, `.index.bin` support, multi-pth zip index pairing |

Always bump `versionCode` and `versionName` in `app/build.gradle.kts` before build. Upstream `main` moved to alpha.10 (`965161b`) after alpha.9; pin to the released commit when the user asks for a specific version.

## 3. Rebase + i18n merge

1. `git fetch origin main`
2. `git branch backup-pro-<old> HEAD`
3. `GIT_EDITOR=true git rebase origin/main`
4. Conflicts are usually `app/build.gradle.kts` and `app/src/main/assets/i18n/en.json`.
5. Resolve `build.gradle.kts`:
   - keep `applicationId = "com.taocrypt.micmask.profiles"`
   - set `versionCode` to upstream+1, `versionName = "<upstream>-th-profiles"`
6. Rebuild translation tables from:
   - upstream `git show HEAD:app/src/main/assets/i18n/en.json`
   - previous fork `en.json` + `th.json`
   - add all fork-only keys to `en.json`
   - translate every upstream key missing from `th.json`
   - verify equal key sets and identical `{0}`/`{1}` placeholders
7. `git add ... && GIT_EDITOR=true git rebase --continue`
8. Verify fork features survived:
   - `saveVoiceProfile` in `MainViewModel.kt`
   - `profileRow` in `LiveFloatService.kt`
   - `thai by` in `I18n.kt`
   - `−/+` nudge and `"ไทย"` dropdown in `V2App.kt`
9. Push with `git push --force` (rebase rewrites history).

## 4. Build signed APK on Kaggle

> GitHub Actions is **not usable** right now: every `Build` run fails in ~1 s with zero steps and the check-run annotation `The job was not started because your account is locked due to a billing issue.` Check it with `GET /repos/hunterklewan/MicMask-Pro-TH/check-runs/<job_id>/annotations`; fix GitHub billing before relying on `.github/workflows/build.yml`. Use the Kaggle kernel for release builds.

```bash
cd ~/micmask-profiles-build
node push.js
export KAGGLE_API_TOKEN=$(cat ~/.kaggle/token)
kaggle kernels status autoscreenlineman/micmask-pro-th-build
kaggle kernels logs autoscreenlineman/micmask-pro-th-build | grep -E 'BUILD SUCCESSFUL|BUILD_DONE|RETURNCODE'
kaggle kernels output autoscreenlineman/micmask-pro-th-build -p /tmp/pro-out
cp /tmp/pro-out/MicMask-Pro-TH.apk /storage/emulated/0/Download/MicMask-Pro-TH.apk
sha256sum /storage/emulated/0/Download/MicMask-Pro-TH.apk
```

`build.sh` installs JDK 17, SDK platform 37, build-tools 37.0.0, NDK `28.2.13676358`, CMake 3.22.1, clones the fork, assembles debug, zipaligns, then signs with `micmask-test.keystore` (alias `micmask`, password `micmasktest`).

## 5. Publish GitHub release

Create release via GitHub API on `hunterklewan/MicMask-Pro-TH`, tag `v<version>-th-profiles`, upload asset named `MicMask-Pro-TH.apk` to `https://uploads.github.com/.../releases/<id>/assets?name=MicMask-Pro-TH.apk`.

## 6. Importing voices through MCP (old test app)

- MCP endpoint: `http://127.0.0.1:8765/mcp`, token in app settings.
- App must be open once after boot (`vscreen launch com.taocrypt.micmask.test --keep`) or MCP reports “UI is not ready”.
- ZIP files are NOT unpacked by `models.import` (it only accepts known `.onnx`/`.bin` names). Extract locally and import `.pth` then `.index`.
- Reliable method: run `python3 -m http.server <port> --bind 127.0.0.1` in the extracted folder, then call `models.import_url` with the local URL.
- Rename source `.pth` to the desired voice id (e.g. `AnniePants.pth`, `Prayuth.pth`).
- Rename `.index.bin` files to `.index` — importer ignores `.index.bin`.
- Faiss indexes must be `IwFl`/`IvFl`; `IxRF` (some HF indexes) is unsupported, so the voice works without retrieval.
- Poll `models.list` until the voice appears and `has_index == true`.

## 7. Per-voice settings design

`MainViewModel.kt` snapshots prefs into `voice_profiles` SharedPreferences keyed by voice id:

- floats: `ai_semis`, `ai_gain`, `pitch_semis`, `pitch_gain`, `ai_index`, `ai_gate`, `ai_rms`, `ai_formant`, `sfx_gain`
- ints: `ai_tier`, `ai_feat_th`, `ai_syn_th`, `ai_mic`, `live_mode`, `voice_tab`
- bools: `ai_hubert_npu`, `ai_pin`, `ai_phase_lock`, `ai_dn_in`, `ai_dn_out`, `monitor`, `force_normal`, `root_mode`, `rec_compat`, `scope_auto`, `sfx_loop`, `grid_layout`
- strings: `fx`, `fx_preset`, `fx_card`, `fx_card_preset`, `ai_vocoder`
- plus `live` pref `aec`

`saveVoiceProfile(quiet)` runs before switching away; `restoreVoiceProfile(quiet)` runs after selecting a voice and at `initFx()`; `pushVoiceProfile()` pushes semis/tune to a running engine.

## 8. Floating panel

`LiveFloatService.kt`: `profileRow` with chips for voice settings, save, restore, and settings; row labels for mode/voice-preset/sound pack; bigger chip touch targets; gesture hint at bottom. No upstream controls removed.

## 9. Troubleshooting faint whisper / AEC

Check `micmask.settings` / `micmask.status` first.

- Voice without index (e.g. Tsukuyomi, `IxRF` source index) sounds airy/breathy. Try semis 0 and formant 0, or use a voice with a valid index.
- If whisper appears with speaker monitoring: enable 回声消除; alpha.7 made AEC3 actually converge (16 kHz + playback-position alignment), alpha.8 made fallback gentle (max 8 dB, no tail swallowing).
- If it is background murmur: gate is already near max at -38 dB; try -40, move mic closer, enable input denoise.
- If it is another speaker: enroll voiceprint ~10 s and use 声纹门限 / 声纹聚焦 (alpha.6+ smoothing/double threshold, duck 20 dB instead of muting).

## 10. In-app model browser (implemented in alpha.9 fork)

- `设置 → 模型仓库` has search (`repoQuery`) and one-tap `downloadRepoModel`.
- `MainViewModel.DEFAULT_REPOS` seeds two repos on first install: official `https://cnb.build/taocrypt/MicMask` (base models + official voices) and `https://raw.githubusercontent.com/hunterklewan/MicMask-Pro-TH/main/models.json` (52 curated well-trained voices: original 14, 4 wok000 256d, 4 ryzusaku v2, and top 30 largest non-`_sing` sxndypz zips as a proxy for more training data).
- `repoManifest` is merged, so base entries from the official repo are used when downloading a voice from the fork repo.
- `ModelRepo.download` allows `.pth`/`.index`/`.index.bin`/`.zip` manifest entries; `downloadRepoModel` then calls `importModelFiles` on the downloaded raw files.
- `importModelFiles(uris, cleanupRaw, nameHint, alias, keepAlive)` extracts `.pth`/`.index`/`.index.bin` from a downloaded ZIP, renames them to `<model-id>.pth` / `<model-id>.index` (multi-pth zips get `<id>_1`, `<id>_2`, and each index is paired to the pth whose name tokens match), then runs PthConvert/IndexConvert, so the voice appears as `AnniePants` (not `repo_<timestamp>_…`) with the Thai alias set.
- If another import is already running, a new one is **queued** instead of silently dropped; the download foreground service is kept alive through conversion (`DownloadService.startImport`) so backgrounding the app no longer kills the import.
- r3 cleans the raw zip/pth/index after the import run (commit `67081da`, after r3, keeps them when conversion produced nothing). `repoInstalled` also counts converted `<id>_stream_*.onnx`, so the catalog shows 已安装 after the zip is cleaned.
- r3 build: `v2.1.1-alpha.9-th-profiles-r3` (versionCode 163, commit `f0247dd`, built on Kaggle 2026-11-28), APK sha256 `45f5950ef2068591f35ab434075ae56277d3806c934c274efb3e9446e129a500`, release `https://github.com/hunterklewan/MicMask-Pro-TH/releases/tag/v2.1.1-alpha.9-th-profiles-r3`. Installs over r2 (same cert).
- EakHRKModel source URL was never recorded; it still needs local import from the old phone copy.
- In-place update keeps models/settings because package and signing key are unchanged; a clean install can restore everything from the in-app repo.
