---
name: micmask
description: >-
  MicMask Pro TH — the single skill for this app. Build, rebase, translate, release and diagnose the
  Thai fork (com.taocrypt.micmask.profiles): upstream Taocrypt/MicMask rebases, Thai i18n merge, per-voice
  profiles, floating panel, YouTube music, Gemini AI talk, Kaggle build + GitHub release pipeline, signing key,
  RVC voice import. Use for any MicMask work; there is no second MicMask skill.
---

# MicMask Pro TH — build, release & maintenance (single skill)

## 0. EVERY TURN: check for a new upstream version first

Before answering anything about MicMask, run `bash ~/mm_vcheck.sh` (prints the latest upstream release tag, the fork's current `versionName`, and how many versions behind). If it is newer, mention it and offer/do the rebase. A background watcher (`~/mm_watch.sh`, every 60 min, log `~/mm_watch.log`) also prints `🔔 มีเวอร์ชันใหม่: <tag>` and pushes a Termux notification; start it with `nohup setsid bash ~/mm_watch.sh >> ~/mm_watch.log 2>&1 &`, stop with `pkill -f 'bash /data/data/com.termux/files/home/mm_watch.sh'` (a plain `pkill -f mm_watch.sh` also kills your own shell because the command line matches).


> This is the **only** MicMask skill. Older `micmask-android-builder` was merged into this file.

## 0. Credentials & signing key (fixed values — never change)

| What | Where | Value |
| --- | --- | --- |
| Signing keystore | `~/micmask-kaggle/micmask-test.keystore` | PKCS12, alias **`micmask`**, store/key password **`micmasktest`** |
| Certificate SHA-256 | printed by every build | **`AD:8F:F0:BA:73:2C:D3:5F:F3:F1:42:3C:00:6B:71:44:E6:5C:D5:CF:99:36:DD:F6:F9:21:E6:98:6B:60:68:63`** (`ad8ff0ba…686863`) |
| Package | `app/build.gradle.kts` | `com.taocrypt.micmask.profiles` (installs over the old app **only** with the same cert) |
| GitHub token | `~/.config/github/token` | read with `cat`, never commit it |
| Kaggle token | `~/.kaggle/token` | `export KAGGLE_API_TOKEN=$(cat ~/.kaggle/token)` |

`scripts/push.js` reads the keystore, base64-embeds it into the Kaggle kernel payload, and `scripts/build.sh`
writes it to `/kaggle/working/micmask-test.keystore` before signing — so **every build is signed with the same key
without any manual step**. If the keystore is ever lost: pull the last Kaggle kernel
(`/api/v1/kernels/pull/autoscreenlineman/micmask-pro-th-build`), decode the `b64decode('<base64>')` blob in it, and
write it back to `~/micmask-kaggle/micmask-test.keystore`; then confirm the cert SHA-256 above before releasing.

**One command (does everything):**

```bash
cd ~/micmask-profiles-build
bash release.sh -m "commit message"            # commit → push → Kaggle build → verify → copy APK to Download/
bash release.sh -m "msg" --release            # …and publish tag v<versionName> + upload the APK
bash release.sh --fetch                       # no rebuild: fetch the last build, verify, copy
bash release.sh --verify-only DIR             # verify an APK already on disk
```

It refuses to continue when the APK's `versionName` differs from `build.gradle.kts` (stale/wrong-branch build),
when the signing cert changed, or when the kernel log has no `BUILD SUCCESSFUL` / `RETURNCODE 0`.

## 1. Repos & devices

- Upstream: `https://github.com/Taocrypt/MicMask.git` (`origin`, default `main`)
- Thai fork: `https://github.com/hunterklewan/MicMask-Pro-TH.git`
- Old Thai translation fork: `https://github.com/hunterklewan/MicMask-Thai.git`
- Fork package: `com.taocrypt.micmask.profiles` (installs beside `com.taocrypt.micmask.test`)
- Fork spec (from `app/build.gradle.kts`): package `com.taocrypt.micmask.profiles`, namespace `com.taocrypt.micmask`, versionCode **180**, versionName **2.1.1-alpha.17-th-profiles-r13**, minSdk **26**, targetSdk **34**, compileSdk **37**, NDK **28.2.13676358**, ABI **arm64-v8a only**, AGP **9.5.0**, Kotlin **2.4.21**, signed with test keystore alias `micmask` (PKCS12, store/key password `micmasktest`). No MCP bridge in this fork.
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
| `2.1.1-alpha.15-th-profiles-r6` | `173eebf` | per-voice auto-save (800 ms debounce, `applyingProfile` guard), manual save/restore buttons removed, wider float panel 318 dp, full-width `field()`/`spinner()`, Thai engine summary |
| `2.1.1-alpha.15-th-profiles-r7` | `173eebf` | YouTube audio blocked by poToken (NewPipeExtractor 0.27 → HTTP 403) → `yt/AltSource.kt` fallback to Piped (`pipedapi.kavin.rocks`) + Invidious (`inv.nadeko.net`); plays every candidate in turn, last error shown in the panel (long-press copies) |
| `2.1.1-alpha.15-th-profiles-r8` | `173eebf` | `capture/DeviceAudio.kt`: real AudioPlaybackCapture via MediaProjection (48 kHz mono) → `MicInjector.pushExtra`, so audio from the **real YouTube app** (any media app) can be sent into the mic without extraction. Needs `FOREGROUND_SERVICE_MEDIA_PROJECTION` + `foregroundServiceType="mediaPlayback\|mediaProjection"` + `LiveFloatService.startForCapture()` **before** `mpm.getMediaProjection()` (Android 14 ordering). sha256 `f30d0e8c…d526`, versionCode 175 |
| `2.1.1-alpha.15-th-profiles-r9` | `173eebf` | YouTube plays **instantly**: `startDownload()` keeps writing a `.part` file, `decodePass(file, startUs)` re-opens it and resumes from the last sample time while bytes keep arriving (starts at ~260 KB), on completion renames and continues; `prefetch()` warms the first search hit. versionCode 176 |
| `2.1.1-alpha.15-th-profiles-r10` | `173eebf` | AI mode checkbox **"ไม่ส่งเสียงเรา (ส่งเฉพาะเสียง AI)"** → `TX_MUTE_VOICE` zeroes the mic path right before `mixSfx/mixMusic`, so only AI/music is sent; restored on `AiTalk.stop()`. versionCode 177 |
| `2.1.1-alpha.16-th-profiles-r11` | `cf0c85d` | fork squashed onto upstream **alpha.16** (Zygisk in-process audio module 2.0 `/dev/micmask`, 传音 WSOLA smooth catch-up, Tailscale remote link, inference node, PC website). Thai 1598 keys (+81 new, all translated). **Gotcha: upstream alpha.16 claims transaction 28 (`TX_SINK`), which collided with our `TX_MUSIC_PUSH=28` → ours renumbered to 40/41/42/43.** AI TTS now tries 3 request shapes × each model (`voiceConfig.voice` → `prebuiltVoiceConfig.voiceName` → no `speechConfig`); new **"🔈 ทดสอบเสียงพูด"** button runs TTS with no mic/reply involved. sha256 `8fbb4255858e962c869edbb71f034042daa7380ecad1fafcae73c964faddd1cd`, versionCode 178, 43,464,639 bytes |
| `2.1.1-alpha.17-th-profiles-r12` | `9424629` | fork on alpha.17 (plugin in its own process → no startup crash, startup-crash dialog + safe mode, "also play aloud while sending" toggle, Tailscale entry moved to Link›Advanced). Thai 1626 keys (+28 translated). sha256 `0d5867107f94eabe171d85a4bb8795ae566dbf891821edbe63ff0a83f05844ae`, versionCode 179 |
| `2.1.1-alpha.17-th-profiles-r13` | `9424629` | `repo/VmSite.kt`: voice-models.com search inside the voice repo page (`POST fetch_data.php`, names kept **exactly** as the site shows them), direct download via Drive (`uc?id=…&confirm=t`) or HuggingFace (`/blob/`→`/resolve/`, hf-mirror fallback), rows without a direct link open the site page. Thai 1632 keys. sha256 `1eee5f0ce466df03062ec783646102f53c55ace4ec71c262ef2bbdb215ec0474`, versionCode 180 |
| `2.1.1-alpha.26-th-profiles-r22` | `5124e4e` | fresh rebuild of r21 (same alpha.26 code, versionCode 189) on request — no code change. sha256 `f917c9418e4f1e9fa3d376d6aa94684c0d3f28d7de473982c835152f38ed82a9`, 43,808,839 bytes |
| `2.1.1-alpha.26-th-profiles-r21` | `5124e4e` | fork on **alpha.26** (alpha.25: link page back to Send + Receive cards that work together, auto remote-voice-change, monitor plays the injected path, virtual NIC detection; alpha.26: vivo TikTok first-utterance regression, AEC reference delay up to 300 ms, hot-swap without dropout, QNN error meanings). **New: ONNX Runtime accelerator picker** in Settings › Other (`cpu` / `xnnpack` / `nnapi`, writes `ep.txt` read by `VcEngine`) — the only route to MediaTek APU/GPU via NNAPI; MediaTek has no QNN. Thai 1792 keys. sha256 `6b314cbfb1d2d1a852496684906b0adb34967b37cc8f69052f5283ff2e49c013`, 43,808,839 bytes, versionCode 188 |
| `2.1.1-alpha.24-th-profiles-r20` | `87c5b7a` | **types chat-reply UI removed** (the user rejected it twice — do not re-add text reply unless explicitly asked). Voice path hardened: `toggleAiTalk()` auto-calls `MainViewModel.toggleLive()` and starts AI 2.5 s later when the mic channel is closed; first run defaults the persona to `sassy` so the AI talks back to teammates. sha256 `d0b81b54239728436bc9e7e563a472be345fdbd2a80eb9bdb1a59f02510f040b`, 43,788,359 bytes, versionCode 187 |
| `2.1.1-alpha.24-th-profiles-r19` | `87c5b7a` | AI answers **through the voice-changer channel** (user: "ทำไมออกเสียงจากไมค์เรา"): the AI row shows `เข้าไมค์เกม` vs `ออกลำโพง (ยังไม่ได้เปิดช่องไมค์)` and offers a one-tap **"🎙 เปิดช่องไมค์ (แปลงเสียง)"** chip wired to `MainViewModel.toggleLive()`; added a settings hint that Android forbids capturing `USAGE_VOICE_COMMUNICATION`, so in-game team chat must be heard via mic (speaker) or the in-process module. sha256 `3fe6f669ef4282b488207cd8016e6702ed81b01626a8c52bba08bf4e595ba142`, versionCode 186 |
| `2.1.1-alpha.24-th-profiles-r18` | `87c5b7a` | **AI typed chat replies** (user wants text answers, not in-game voice): `GeminiAi.TONES` (savage "กวนตีน · ด่ามาด่ากลับ", roast, deadpan, funny, polite) + `textReply(ctx, said, tone)` (text-only call, `maxOutputTokens 120`, `gem_tone` pref), float-panel `💬` chip opens `showChatReplyDialog()` with copy + speak (`AiTalk.speakText`). RoV voice game mode stays in ⚙ for voice chat. Thai 1788 keys. sha256 `7756c1ace83df998f38b859d4841d887f6686103a46e09f5e1deb9f259feb975`, 43,792,455 bytes, versionCode 185 |
| `2.1.1-alpha.24-th-profiles-r17` | `87c5b7a` | fork on **alpha.24** (= alpha.23 + a rename): OPPO watchdog no longer disarms when the process is unreadable, bluetooth-mic silent rebuild + fallback to phone mic, module build 3, "Reset sources", log export bundles filtered logcat. Plus **RoV game mode** for AI talk: personas `rov_team/rov_igl/rov_fun`, `GAME_RULES_ROV` prompt (≤8 words, in-game vocabulary only), `maxOutputTokens 60`, segments capped at 6 s with a 3 s gap so the AI does not hog team voice. Thai 1774 keys (+30 translated). sha256 `4d1e8929da8293e4f1be6045b501c19e7738d33ee6c2469c2f6881831d8db20f`, 43,784,263 bytes, versionCode 184 |
| `2.1.1-alpha.22-th-profiles-r16` | `3b6409a` | fork on **alpha.22** (alpha.19 regression: injector no longer disarms when the app is frozen — only when the process is gone/killed, or stuck 30 min; game mic no longer switched to the call source on phones where the conflict is confirmed; thread count capped at the big-core count incl. manual overrides; SM7550 NPU trial; in-process feed lists running targets + one-tap restart; share/"open with" merged into "Import to MicMask"; link page reordered + collapsed; tutorial rewritten). Thai 1752 keys (+16 translated). sha256 `e2f786fb4ab59b9c9e048f62bec44ab2a56d448ca592d06369ce2fecf163daea`, 43,759,687 bytes, versionCode 183 |
| `2.1.1-alpha.21-th-profiles-r15` | `2bfb0b2` | fork squashed onto upstream **alpha.21** (alpha.18–21: vivo/iQOO muted-recording source switching, injector singleton + watchdog `TX_GUARD=29`, param-debounce + auto-recover from stuck inference, OOM hardening, link 4-mode page, perf overlay, tunnel no-encrypt, ±24 semitones / ±24 dB, IVF-SQ index, share-to-import). Thai 1741 keys (+102 translated). **Gotcha repeated: alpha.21 added `TX_GUARD = 29` and our music ids are 40–43 → still fine, but the merge again dropped a `/**` opener → “Expecting member declaration” on a comment line.** sha256 `96e4713b338ae310a4b7ea67aae342cd6814d5ac36a752352c2def2e5fcc57b0`, 43,731,015 bytes, versionCode 182 |
| `2.1.1-alpha.17-th-profiles-r14` | `9424629` | AI talk can hear **device/game audio**: `DeviceAudio.tap` (48k→16k decimation) feeds the same VAD as the mic; input-source spinner (mic / device / both, default both); `AiTalk.phase` (`listen/think/speak/needcap/err`) rendered as a coloured dot with “into the in-game mic” vs “speaker only” routing note; capture permission requested from the AI start path and re-attached by an `AiTapWatch` poller. versionCode 181 |
| `2.1.1-alpha.15-th-profiles-r4` | `173eebf` | per-voice save/restore now in the app settings page, Thai for the engine summary line (`benchText()` maps the shell-built Chinese summary at display time), proper Thai audio terms for effects/SFX (รีเวิร์บ, ดีเลย์, คอรัส, …). sha256 `ec7c0df51e5f92e5bd36a6ab8d2e94fbb56e201e12a23feb9a623763ed300cd6`, versionCode 171 |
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

**Injector channel** (`InjectorService`): `TX_MUSIC_PUSH` (**40** = byte[] s16le 48 kHz mono + gain float → returns queued ms), `TX_MUSIC_STOP` (**41**), `TX_MUSIC_BUF` (**42**), `TX_MUTE_VOICE` (**43** = int 0/1, zeroes the mic path before `mixSfx`/`mixMusic`). Ids 28–30 belong to upstream (`TX_SINK`/`SINK_MAGIC` from alpha.16) — never reuse them. `mixMusic` runs right after `mixSfx`, i.e. after the FX chain, so music/AI voice is never voice-changed and mixes with the live voice. Queue is capped at 5 s (oldest chunks dropped). App side: `MicInjector.pushExtra/stopExtra/extraBuf/setMuteVoice`.

**YouTube play-while-downloading** (r9): `startDownload()` returns a `Download` handle (`file`, `part`, `@Volatile done/bytes/error`) and keeps appending on a background thread. `decodePass(file, startUs)` seeks to `startUs`, decodes to EOF, returns the last `sampleTime`; the caller loops, sleeping 200 ms between passes while `!done`, so audio starts at ~260 KB instead of after the whole file. `prefetch()` downloads the first search result silently so the first tap is instant. Cached clips (`cacheDir/music/yt_<id>_<idx>.bin`) replay with no network at all.

**Device audio capture** (`capture/DeviceAudio.kt`, r8): AudioPlaybackCapture on a `MediaProjection` — `AudioRecord` with `AudioPlaybackCaptureConfiguration.Builder(mp).addMatchingUsage(USAGE_MEDIA/GAME/UNKNOWN)`, 48 kHz mono, 100 ms chunks → `pushExtra`. Hard limits: **voice-communication audio can never be captured**, DRM (Spotify/Netflix) yields silence, and the source app must not set `allowAudioPlaybackCapture=false`. Foreground service must declare the `mediaProjection` type and start **before** `getMediaProjection()`.

**YouTube** (`yt/YtMusic.kt`): `NewPipeExtractor:v0.27.1` from `maven("https://jitpack.io") { includeGroup("com.github.TeamNewPipe") }` (GPL-3.0, same license as MicMask). API notes for v0.27.1: use `ServiceList.YouTube` directly (there is **no** `ServiceList.YouTube.service` getter), `svc.getSearchExtractor(query)` (no `SearchQueryHandlerFactory`), `StreamInfo.getInfo(svc, url)`, `Downloader` is an abstract class → implement `execute(Request)` and build `Response(code, message, Map<String,List<String>>, body, latestUrl)`; `initialPage.items` needs an explicit `List<InfoItem>` cast loop (Kotlin `iterator()` ambiguity). Flow: search → pick progressive m4a audio stream → download to `cacheDir/music` → MediaCodec decode → mono → `Resampler(srcRate, 48000)` chunked → `pushExtra` paced by `extraBuf() < 600 ms`.

**AI talk** (`ai/GeminiAi.kt`, `ai/AiTalk.kt`): one Gemini key does STT+LLM+TTS. `generateContent` on `v1beta` with `x-goog-api-key`; chat call sends `inlineData` audio/wav (16 kHz mono) plus persona text. **TTS must not be shape-locked**: r11 loops `speechConfig.voiceConfig.voice` → `speechConfig.voiceConfig.prebuiltVoiceConfig.voiceName` → no `speechConfig` at all, over every configured model, and keeps the last error. A silent AI is almost always a shape rejection, not a network problem — use the **"🔈 ทดสอบเสียงพูด"** button (`AiTalk.testVoice()`) which TTS-es a fixed Thai sentence with no mic and no reply, then reports `เข้าวงจรไมค์`/`ออกลำโพง` or the raw error. 3.8 TTS unary returns a full WAV (parse RIFF) while older/streaming returns raw PCM 24 kHz → resample to 48 kHz. Mic loop: 16 kHz `VOICE_RECOGNITION`, 20 ms frames, gate −38 dB, 700 ms silence ends a segment, 15 s cap, half-duplex while the AI speaks. Models baked into the UI dropdowns (verified against the official pricing page 2026-11): chat `gemini-3.5-flash-lite` (default), `gemini-3.6-flash`, `gemini-3.8-flash`, `gemini-4-hydrogen/argon/neon`; TTS `gemini-3.8-flash-lite-tts` (default, $6/1M audio tokens) / `gemini-3.8-flash-tts` ($9, Thai officially listed); 30 prebuilt voices (Kore default). Audio tokens = 25/s → a 5 s reply ≈ $0.0008. There is **no** `gemini-3.8-flash-lite` LLM id (lite = 3.5).

**Fast APK download**: `kaggle kernels output` hangs/stalls on this kernel (output dir contains `android-sdk/`). Query `GET https://www.kaggle.com/api/v1/kernels/output?userName=<u>&kernelSlug=<k>` for the per-file `kaggleusercontent.com` URL of `MicMask-Pro-TH.apk` and `curl -L -C -` it (~43 MB in ~30 s, resumable). `release.sh --fetch` does exactly this.

## 12. Rebase onto a new upstream release (runbook that works)

Squash-patch every time; never commit-by-commit rebase (`en.json` re-conflicts on each step).

```
cd ~/mm-fork
git fetch upstream main                     # upstream = https://github.com/Taocrypt/MicMask.git
git branch -f backup-<old> HEAD
git log --oneline -1 upstream/main          # note the released commit, e.g. cf0c85d for alpha.16
git diff --binary <old-base>..backup-<old> > ~/fork_<old>.patch   # --binary is mandatory (icons)
git checkout -B a<n> upstream/main
git apply --3way ~/fork_<old>.patch
```

Expected conflicts: `app/build.gradle.kts`, `app/src/main/assets/i18n/en.json`, sometimes `inject/InjectorService.kt`.

1. `build.gradle.kts`: keep `applicationId = "com.taocrypt.micmask.profiles"`, set `versionCode` = previous+1 and `versionName = "<upstream>-th-profiles-<rN>"`.
2. `en.json` / `th.json`: rebuild in python, never hand-merge — upstream (new) `en.json` + `{fork keys not present in the OLD upstream en.json}`; `th.json` = for every final key take the old Thai value, else the English one. Keep the helper files under `~/mm_i18n/` (`a16.json`, `a15.json`, `fork.json`, `th_fork.json`, `en_final.json`, `th_final.json`).
3. Dump the new upstream keys (`zh ||| en`) and translate all of them into Thai before building; leftover `th == en` entries are visible bugs in the UI. r11 translated the 81 alpha.16 keys this way (final: 1598 keys, key sets identical).
4. **Transaction-id collisions**: `grep -n "const val TX_" inject/InjectorService.kt` on both sides. alpha.16 took 28 (`TX_SINK`); the fork's music/mute ids live at **40–43**. Renumber ours, never upstream's.
5. Verify the fork survived: `yt/`, `ai/`, `capture/` dirs exist, `grep -c TX_MUTE_VOICE`, `grep -c "if (muteVoice)"` == 2 (both live loops), `grep -c "mixMusic("` matches the upstream loop count, `MainViewModel.saveVoiceProfile`, `I18n.thai by`.
6. `git branch -f main HEAD` **before** pushing, then `git push -f <token-url> HEAD:main`; confirm `PUSH_OK`, then build.
7. Build: `cd ~/micmask-profiles-build && nohup bash release.sh > ~/mm_rN.log 2>&1 &` (~17 min: RUNNING → COMPLETE → fetch/verify). On `KernelWorkerStatus.ERROR`, extract the compile errors with the JSON-lines parser (`kaggle kernels logs ... | python3 -c "re.findall(r'^e: .*', txt, re.M)"`), fix, re-push, rebuild.
8. Known breakages from a bad merge: a dropped `/**` or `*/` around a merged const block ("Expecting member declaration" pointing at a comment line), and Kotlin inferring `Pair<List<Cand>, Serializable>` for `a to (b to c)` when one side is a platform type — spell out `Pair<List<Cand>, Pair<String, Int>>(...)`.

## 13. What alpha.16 brought (r11 base)

- **Zygisk in-process audio module 2.0**: shared channel `/dev/micmask` plus a closed `AudioRecord.read` loop, so the changed voice goes straight into the target app's recording reads and MicMask stops fighting the target app for the mic. Per-app whitelist (empty by default, running apps must restart, games may trip anti-cheat). Automatic fallback to AudioPolicy injection with a visible reason (no module / Zygisk inactive / missing `/dev/micmask` → reboot / old service / empty whitelist). Credits GlassMic (GPL-3.0) in NOTICE.
- **传音 buffer catch-up**: WSOLA 5–15 ms splices in voiced sections; constant-tone high-water mark ~104 ms → ~90 ms, music stays near target+25 ms instead of growing.
- **Remote link (Tailscale, experimental)**: plugin downloaded on demand (SHA-256 checked, mirror speed-test), Tailscale/Headscale login in the browser, tailnet addresses merged into the Link page's "this device" list and QR.
- **Inference node (experimental)**: a weak phone sends raw voice and a paired phone returns it changed with its own voice (`请对方代为变声` / `为对方变声`, Receive must be on), with remote CPU / battery-temperature status lines.
- Website: the phone page serves the module, desktop visitors get the PC build.

## 14. voice-models.com integration (r13)

The user asked for the [voice-models.com](https://voice-models.com) catalog inside the app **with the site's own titles unchanged** — do not strip `[RVC v2]` / `[xxx Epochs]` / `[RMVPE]` suffixes, that is the point of the request.

- The site is PHP server-side rendered. The list API is `POST https://voice-models.com/fetch_data.php` with `search=<text>&page=<n>`, answering `{"table":"<tr>…</tr>","pagination":"…"}`. `search` is full-text and ASCII-ish: `thai` works, raw Thai characters return nothing, and a `search[value]=` param is ignored (that is a DataTables convention it does not use).
- Each `<tr>` carries `/model/<id>`, `class='fs-5'>NAME</a>`, a `NN.NN MB` badge, and the real download target percent-encoded inside `https://easyaivoice.com/run?url=…`. Parse the id/name/size with regex, then URL-decode that `url=` param and classify:
  - `drive.google.com/uc?id=ID` or `/file/d/ID` → `https://drive.google.com/uc?id=ID&export=download&confirm=t`
  - `huggingface.co/<u>/<r>/blob/main/<file>.zip|pth` → `/resolve/main/...` (try `hf-mirror.com` first, fall back to huggingface.co)
  - anything else ending `.pth|.zip|.index` → use as-is
  - no direct link (some rows only have the site page) → keep `url` empty; the UI opens `pageUrl` in the browser instead of failing.
- Only ~20 % of rows have a direct Drive link; the rest are HuggingFace zips. **Zips go through the normal `importModelFiles()` path**, which already handles multi-file zips (`pth` + `index`), so nothing new is needed after download.
- Implementation: `repo/VmSite.kt` (`search`, `download`, JSON unescape with `\/` and `\uXXXX`), `MainViewModel.vmSearch/vmDownload` (+ `vmQuery/vmItems/vmBusy` state), `VmSiteSection()` in `ui2/V2App.kt` inside the model-repo page.
- Verify parsing outside the app before building: Python replicating the same regexes on a saved response is enough (`<tr>` split → id/name/size/drive-id counts). Kotlin regexes need `\\\\` for `\.` when written inside `Regex("…")`.

## 15. NPU / accelerator reality check (asked 2026-12-01)

- **Snapdragon only** has the QNN path: `QnnPack.archOf()` maps `SM8350→V68 … SM8850→V81`; anything else (MediaTek `MT*`, Tensor, Exynos) returns null, so MicMask runs **CPU (ONNX Runtime, NEON)** there. `VcEngine.load(ep=…)` accepts `cpu | xnnpack | nnapi`; `nnapi` is the only door to a MediaTek APU/GPU and in practice most RVC ops fall back to CPU.
- The user's own `/storage/emulated/0/AndroidCSProjects/Aimai` proves the *other* accelerators work: it uses **ncnn (android-vulkan) with Vulkan compute on Mali**, FP16 packed/storage/arithmetic + INT8 inference, 1 CPU thread, Winograd/sgemm convs, SLM + coopmat tuning, ~3 MB YOLO-style model quantized with `ncnn2int8`. That is GPU compute, **not** MediaTek's NPU (no NeuroPilot SDK anywhere).
- Consequence for RVC: ONNX Runtime has **no Vulkan EP on Android**, so the ncnn-on-Mali trick cannot be reused without converting the whole HuBERT/RMVPE/net_g/vocoder chain to ncnn. Realistic Dimensity wins: streaming models, thread count ≤ big cores, `parallel.txt`, and trying `ep.txt = nnapi` to see if anything offloads.
