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
- Fork spec (from `app/build.gradle.kts`): package `com.taocrypt.micmask.profiles`, namespace `com.taocrypt.micmask`, versionCode **168**, versionName **2.1.1-alpha.15-th-profiles**, minSdk **26**, targetSdk **34**, compileSdk **37**, NDK **28.2.13676358**, ABI **arm64-v8a only**, AGP **9.5.0**, Kotlin **2.4.21**, signed with test keystore alias `micmask` (PKCS12, store/key password `micmasktest`). No MCP bridge in this fork.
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
| `2.1.1-alpha.9-th-profiles-r4` | `fe0489a` | startup auto-scan of model dirs (zip/pth/index left by lost imports), manual "扫描模型目录" button, visible early-return toasts, download/import logging; fixes import lost when Activity is destroyed mid-download |
| `2.1.1-alpha.15-th-profiles` | `173eebf` | fork squashed onto upstream alpha.15 (传音 auto-connect no longer sends back, TikTok press-to-talk routing, NPU trial fix, wake lock + exit reason, voice export, Bluetooth headset mic, device-name setting removed) keeping AI talk + YouTube music + per-voice profiles; Thai 1482 keys. **Gotcha:** the squash patch must be taken from the branch that actually holds the newest commits (`f3d2f81`), not from a stale local `main` — otherwise you silently rebuild old code. APK sha256 `73fe16041a2c5a9ade5e53a1f40590e4c73273dd367ab719ca693290f0f3fb80`, no GitHub release published |
| `2.1.1-alpha.14-th-profiles-r2` | `454a4fa` | YouTube music in the floating panel (NewPipeExtractor v0.27.1 via JitPack) + AI talk mode (Gemini key: audio-in → reply → Gemini TTS → mic). Injector gained `TX_MUSIC_PUSH/STOP/BUF` (chunked 48 kHz mono PCM mixed after the FX chain). APK sha256 `8754d05c52e57b371c963b9c1c878e426644cb70b94ade6262d3316e9395ea28`, versionCode 166, built on Kaggle, **no GitHub release published** (user asked to skip if it risks GitHub rules) |
| `2.1.1-alpha.14-th-profiles` | `454a4fa` | fork squashed onto upstream alpha.14 (传音 Link tab, alpha.10–14 fixes), Thai i18n grown to 1416 keys (+164 new), versionCode 165; APK sha256 `6b061f9f5bbbe8099085986ae777cbb7ce824014887b1c2c2bd72d7dc0abd4ed` |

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

**Fast path for long jump (18 commits, alpha.9 → alpha.14, 2026-11-28)**: rebasing every fork commit re-conflicts `en.json` each time. Squash instead — it was used for `2.1.1-alpha.14-th-profiles`:

1. `git checkout -B main-new upstream/main`
2. `git diff --binary <old-base>..<backup-branch> > ~/fork.patch` (`--binary` is required, or icons fail with "patch does not apply")
3. `git apply --3way ~/fork.patch` → only `app/build.gradle.kts` and `i18n/en.json` conflict
4. Resolve `en.json` by rebuilding it in python: upstream dict, then add fork-only keys; rebuild `th.json` the same way with new Thai values (keep `{0}` placeholders identical)
5. Commit once on `main-new`, then **`git branch -f main main-new` BEFORE pushing**. Pushing `git push url main` while the rebase result lives on another branch silently ships the OLD fork (`354b17e`) and Kaggle happily rebuilds alpha.9 — the APK sha256 comes out identical to the previous release. Always re-read `commits/main` via the API after pushing.

## 4. Build signed APK on Kaggle

> GitHub Actions is **not usable** right now: every `Build` run fails in ~1 s with zero steps and the check-run annotation `The job was not started because your account is locked due to a billing issue.` Check it with `GET /repos/hunterklewan/MicMask-Pro-TH/check-runs/<job_id>/annotations`; fix GitHub billing before relying on `.github/workflows/build.yml`. Use the Kaggle kernel for release builds.

**One command (preferred):** `~/micmask-profiles-build/release.sh` does commit → push → verify remote HEAD → kernel push → poll → log gate → download only the APK → verify versionName + signing cert → copy to `Download/` → optionally publish the release.

```bash
cd ~/micmask-profiles-build
bash release.sh -m "2.1.1-alpha.15：…"                 # build what you just pushed
bash release.sh -m "…" --release                     # …and create tag v<versionName> + upload APK
bash release.sh --verify-only ~/.mm_out.abc123        # skip Kaggle: re-verify an existing output dir
bash release.sh --fetch                               # no rebuild: fetch the APK of the last completed run
bash release.sh --verify-only ~/dir --release --force # re-attach the APK to an existing release tag
```

The kernel's output dir also contains `android-sdk/` (tens of thousands of files), and `kaggle kernels output` keeps hanging on it after the APK arrives — the script downloads in the background, stops the CLI once the file stops growing, and only then continues.

It fails loudly on the two mistakes that actually happen: a kernel output whose manifest versionName does not match `build.gradle.kts` (stale output / wrong branch pushed) and a changed signing cert. Useful env overrides: `REPO`, `BUILD_DIR`, `KERNEL`, `GH_REPO`, `DOWNLOAD_TO`, `POLL_MAX` (default 60 × 45 s).

Manual equivalent (if the script is unavailable):

```bash
cd ~/micmask-profiles-build
node push.js
export KAGGLE_API_TOKEN=$(cat ~/.kaggle/token)
kaggle kernels status autoscreenlineman/micmask-pro-th-build
kaggle kernels logs autoscreenlineman/micmask-pro-th-build | grep -E 'BUILD SUCCESSFUL|BUILD_DONE|RETURNCODE'
kaggle kernels output autoscreenlineman/micmask-pro-th-build -p ~/.mm_out --file-pattern '^MicMask-Pro-TH\.apk$' -o
cp ~/.mm_out/MicMask-Pro-TH.apk /storage/emulated/0/Download/MicMask-Pro-TH.apk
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

`sfxRow` renders the imported sound packs as chips: tap = `vm.playSound(id)` (mixed into the injected mic), long-press = `vm.playSoundSpeaker(id)` (speaker only). `SoundBoard` stores every asset as raw 48 kHz mono s16le `.pcm` (`SoundBoard.SR`, `MAX_SEC = 600`), so mp3/m4a/ogg/flac/opus/wav music imports already work and `InjectorService.mixSfx` mixes them **after** the FX chain (music is not voice-changed) with `sfxLoop` support. Playing straight from a YouTube URL is not feasible in-app: `AudioPlaybackCapture`/MediaProjection is blocked for YouTube (no `allowAudioPlaybackCapture`, DRM), and an embedded extractor would need nsig/signature deciphering. The supported route is download (yt-dlp in Termux / Seal / NewPipe) → import into a "เพลง" group → plays from the floating panel.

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
- **Root cause of "no import dialog" (confirmed from a real r3 log export):** the download runs in `viewModelScope`; when the Activity is destroyed before the download finishes, the coroutine is cancelled right after `仓库下载完成 X.zip` (file already renamed into `files/models/`) and `importModelFiles` never runs — no error, no dialog. The leftover zip then sits in `files/models/` forever (r3 does not rescan on launch). Reproduced on SM-X730: 116 MB `OonoTsukuyo.zip` + `YuragiMomoka_v2.zip` downloaded while the Activity was dead, never imported.
- r4 fixes it with `scanModelFolder()` in `init` (scans `ModelStore.candidateDirs`, i.e. `getExternalFilesDir/models` + `files/models`, for `.zip/.pth/.index/.index.bin` > 1 KB, skips `.part`, remembers `name:size:lastModified` in prefs `autoImportSeen`) plus a manual `扫描模型目录` button in the repo header; it also logs `仓库下载 … ok=…`, `开始导入 …` and shows toasts on the early returns (`liveOn`, null manifest). Verified on device: first r4 launch found the two leftover zips, converted them, and the voice list gained `OonoTsukuyo` (111.3 MB, auto-selected) and `YuragiMomoka_v2` (102.3 MB) with no dialog needed.
- r4 build: `v2.1.1-alpha.9-th-profiles-r4` (versionCode 164, commit `fe0489a`, built on Kaggle 2026-11-28), APK sha256 `9ed5ac48359f473a5ee947bca434cdddc639442296ee4cae8e58a61b72848159`, release `https://github.com/hunterklewan/MicMask-Pro-TH/releases/tag/v2.1.1-alpha.9-th-profiles-r4`. Installed over r3 via the on-device package installer (same cert `AD:8F:F0:BA…`).
- EakHRKModel source URL was never recorded; it still needs local import from the old phone copy.
- In-place update keeps models/settings because package and signing key are unchanged; a clean install can restore everything from the in-app repo.


## 11. YouTube music + AI talk (fork r2)

**Injector channel** (`InjectorService`): `TX_MUSIC_PUSH` (byte[] s16le 48 kHz mono + gain float → returns queued ms), `TX_MUSIC_STOP`, `TX_MUSIC_BUF`. `mixMusic` runs right after `mixSfx`, i.e. after the FX chain, so music/AI voice is never voice-changed and mixes with the live voice. Queue is capped at 5 s (oldest chunks dropped). App side: `MicInjector.pushExtra/stopExtra/extraBuf`.

**YouTube** (`yt/YtMusic.kt`): `NewPipeExtractor:v0.27.1` from `maven("https://jitpack.io") { includeGroup("com.github.TeamNewPipe") }` (GPL-3.0, same license as MicMask). API notes for v0.27.1: use `ServiceList.YouTube` directly (there is **no** `ServiceList.YouTube.service` getter), `svc.getSearchExtractor(query)` (no `SearchQueryHandlerFactory`), `StreamInfo.getInfo(svc, url)`, `Downloader` is an abstract class → implement `execute(Request)` and build `Response(code, message, Map<String,List<String>>, body, latestUrl)`; `initialPage.items` needs an explicit `List<InfoItem>` cast loop (Kotlin `iterator()` ambiguity). Flow: search → pick progressive m4a audio stream → download to `cacheDir/music` → MediaCodec decode → mono → `Resampler(srcRate, 48000)` chunked → `pushExtra` paced by `extraBuf() < 600 ms`.

**AI talk** (`ai/GeminiAi.kt`, `ai/AiTalk.kt`): one Gemini key does STT+LLM+TTS. `generateContent` on `v1beta` with `x-goog-api-key`; chat call sends `inlineData` audio/wav (16 kHz mono) plus persona text; TTS call sets `generationConfig.responseModalities=["AUDIO"]` + `speechConfig.voiceConfig.prebuiltVoiceConfig.voiceName`; 3.8 TTS unary returns a full WAV (parse RIFF) while older/streaming returns raw PCM 24 kHz → resample to 48 kHz. Mic loop: 16 kHz `VOICE_RECOGNITION`, 20 ms frames, gate −38 dB, 700 ms silence ends a segment, 15 s cap, half-duplex while the AI speaks. Models baked into the UI dropdowns (verified against the official pricing page 2026-11): chat `gemini-3.5-flash-lite` (default), `gemini-3.6-flash`, `gemini-3.8-flash`, `gemini-4-hydrogen/argon/neon`; TTS `gemini-3.8-flash-lite-tts` (default, $6/1M audio tokens) / `gemini-3.8-flash-tts` ($9, Thai officially listed); 30 prebuilt voices (Kore default). Audio tokens = 25/s → a 5 s reply ≈ $0.0008. There is **no** `gemini-3.8-flash-lite` LLM id (lite = 3.5).

**Fast APK download**: `kaggle kernels output` hangs/stalls on this kernel (output dir contains `android-sdk/`). Query `GET https://www.kaggle.com/api/v1/kernels/output?userName=<u>&kernelSlug=<k>` for the per-file `kaggleusercontent.com` URL of `MicMask-Pro-TH.apk` and `curl -L -C -` it (~43 MB in ~30 s, resumable). `release.sh --fetch` does exactly this.
