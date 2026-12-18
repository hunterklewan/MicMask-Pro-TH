#!/bin/bash
# MicMask Pro TH — one-command release pipeline.
#
#   bash release.sh -m "commit message"          # commit + push main, build on Kaggle, verify, copy APK to Download
#   bash release.sh -m "msg" --release           # ... and publish a GitHub release with the APK attached
#   bash release.sh --no-push -m "msg"           # commit only (build what is already on GitHub)
#   bash release.sh --verify-only DIR            # skip the build: verify DIR's APK, copy it, optionally release
#   bash release.sh --fetch                      # skip the kernel run: fetch the APK of the last completed run
#
# Everything that needs a secret reads it from disk; nothing is hardcoded in git.
set -uo pipefail

REPO=${REPO:-/data/data/com.termux/files/home/mm-fork}
BUILD_DIR=${BUILD_DIR:-/data/data/com.termux/files/home/micmask-profiles-build}
KERNEL=${KERNEL:-autoscreenlineman/micmask-pro-th-build}
GH_REPO=${GH_REPO:-hunterklewan/MicMask-Pro-TH}
APK_NAME=${APK_NAME:-MicMask-Pro-TH.apk}
DOWNLOAD_TO=${DOWNLOAD_TO:-/storage/emulated/0/Download}
EXPECTED_CERT=${EXPECTED_CERT:-ad8ff0ba732cd35ff3f1423c006b7144e65cd5cf9936ddf6f921e6986b606863}
POLL_MAX=${POLL_MAX:-60}          # 60 * 45 s = 45 min
GH_TOKEN_FILE=${GH_TOKEN_FILE:-$HOME/.config/github/token}
KAGGLE_TOKEN_FILE=${KAGGLE_TOKEN_FILE:-$HOME/.kaggle/token}

MSG=""; DO_PUSH=1; DO_RELEASE=0; VERIFY_ONLY=""; FORCE=0; FETCH=0
while [ $# -gt 0 ]; do
  case "$1" in
    -m|--message) MSG="$2"; shift 2;;
    --no-push) DO_PUSH=0; shift;;
    --release) DO_RELEASE=1; shift;;
    --verify-only) VERIFY_ONLY="$2"; shift 2;;
    --fetch) FETCH=1; shift;;
    --force) FORCE=1; shift;;
    -h|--help) sed -n '2,14p' "$0"; exit 0;;
    *) echo "unknown arg: $1"; exit 64;;
  esac
done

say() { printf '\n\033[1m== %s\033[0m\n' "$*"; }
die() { printf '\033[31mFAILED: %s\033[0m\n' "$*" >&2; exit 1; }

[ -f "$GH_TOKEN_FILE" ] || die "missing GitHub token at $GH_TOKEN_FILE"
GH_TOKEN=$(tr -d ' \n' < "$GH_TOKEN_FILE")
export KAGGLE_API_TOKEN=${KAGGLE_API_TOKEN:-$(tr -d ' \n' < "$KAGGLE_TOKEN_FILE" 2>/dev/null)}

# ---------- version ----------
ver_field() { grep -oE "$1 = \"?[0-9A-Za-z.\-]+" "$REPO/app/build.gradle.kts" | head -1 | sed 's/.*= "\?//'; }
VERSION=$(ver_field versionName); VCODE=$(ver_field versionCode)
[ -n "$VERSION" ] && [ -n "$VCODE" ] || die "cannot read versionName/versionCode from $REPO/app/build.gradle.kts"
TAG="v$VERSION"
say "target: $VERSION (versionCode $VCODE, tag $TAG)"

# ---------- commit + push ----------
if [ -z "$VERIFY_ONLY" ] && [ -n "$MSG" ]; then
  say "commit + push"
  cd "$REPO" || die "no repo at $REPO"
  if [ -n "$(git status --porcelain)" ]; then
    git add -A
    git -c user.name="hunterklewan" -c user.email="hunterklewan@users.noreply.github.com" commit -q -m "$MSG" || die "commit failed"
  else
    echo "working tree clean; nothing to commit"
  fi
  if [ "$DO_PUSH" = 1 ]; then
    git push -f -q "https://hunterklewan:${GH_TOKEN}@github.com/${GH_REPO}.git" HEAD:main || die "push failed"
    LOCAL=$(git rev-parse HEAD)
    REMOTE=$(curl -s -H "Authorization: Bearer $GH_TOKEN" "https://api.github.com/repos/${GH_REPO}/commits/main" |
             python3 -c 'import json,sys; print(json.load(sys.stdin).get("sha",""))')
    [ "$LOCAL" = "$REMOTE" ] || die "remote main is $REMOTE, local HEAD is $LOCAL — the kernel would clone stale code (did you push the branch the rebase result lives on?)"
    echo "remote main == local HEAD ($LOCAL)"
  fi
fi

# ---------- build on Kaggle ----------
# kaggle CLI hangs on this kernel's big output dir even when only the APK matches,
# so the download runs in the background and is stopped once the file stops growing.
fetch_apk() {
  # kaggle CLI ช้ามาก/ค้างกับ output ที่มี android-sdk หมื่นไฟล์ → ขอ URL ตรงรายไฟล์จาก API แล้ว curl (resume ได้)
  OUT=$(mktemp -d "$HOME/.mm_out.XXXXXX")
  local url
  url=$(curl -s -H "Authorization: Bearer $KAGGLE_API_TOKEN" \
        "https://www.kaggle.com/api/v1/kernels/output?userName=${KERNEL%%/*}&kernelSlug=${KERNEL##*/}" |
        python3 -c "import json,sys;d=json.load(sys.stdin);print(next((f['url'] for f in d['files'] if f.get('fileName')=='${APK_NAME}'),''))")
  [ -n "$url" ] || { echo "APK not in kernel output yet"; return 1; }
  local i
  for i in 1 2 3 4 5; do
    curl -sL -C - --retry 3 --retry-delay 3 --connect-timeout 20 -o "$OUT/$APK_NAME" "$url" || true
    if python3 -c "import zipfile,sys; zipfile.ZipFile(sys.argv[1]).namelist()" "$OUT/$APK_NAME" 2>/dev/null; then return 0; fi
    sleep 5
  done
  return 1
}

OUT=""
if [ -n "$VERIFY_ONLY" ]; then
  OUT="$VERIFY_ONLY"
  say "verify-only: using APK in $OUT"
elif [ "$FETCH" = 1 ]; then
  say "fetch APK of the last completed run"
  fetch_apk || die "download failed (is the kernel COMPLETE?)"
else
  say "push kernel"
  ( cd "$BUILD_DIR" && node push.js ) | tee "$HOME/.mm_kernel_push.log" | tail -1
  grep -q '"error":""' "$HOME/.mm_kernel_push.log" || die "kernel push rejected: $(tail -1 "$HOME/.mm_kernel_push.log")"
  KV=$(grep -oE '"versionNumber":[0-9]+' "$HOME/.mm_kernel_push.log" | head -1 | cut -d: -f2)
  echo "kernel version $KV submitted"

  say "wait for kernel (up to $((POLL_MAX*45/60)) min)"
  st=""
  for i in $(seq 1 "$POLL_MAX"); do
    st=$(kaggle kernels status "$KERNEL" 2>&1)
    printf '%s %s\n' "$(date +%H:%M:%S)" "$st"
    case "$st" in
      *COMPLETE*) break;;
      *ERROR*|*FAIL*|*CANCEL*) die "kernel did not complete: $st";;
    esac
    sleep 45
  done
  case "$st" in *COMPLETE*) ;; *) die "kernel still not complete after $((POLL_MAX*45/60)) min";; esac

  say "check build log"
  kaggle kernels logs "$KERNEL" > "$HOME/.mm_kernel.log" 2>&1
  grep -q 'BUILD SUCCESSFUL' "$HOME/.mm_kernel.log" || { tail -40 "$HOME/.mm_kernel.log"; die "no BUILD SUCCESSFUL in log (full log: $HOME/.mm_kernel.log)"; }
  grep -q 'RETURNCODE 0' "$HOME/.mm_kernel.log"      || { tail -40 "$HOME/.mm_kernel.log"; die "RETURNCODE != 0 (full log: $HOME/.mm_kernel.log)"; }
  grep -oE 'BUILD SUCCESSFUL[^\\]*' "$HOME/.mm_kernel.log" | head -1

  say "download APK"
  fetch_apk || die "output download failed"
fi

APK="$OUT/$APK_NAME"
[ -f "$APK" ] || APK=$(find "$OUT" -maxdepth 2 -name "$APK_NAME" | head -1)
[ -n "$APK" ] && [ -f "$APK" ] || die "APK not found in $OUT"

# ---------- verify ----------
say "verify APK"
python3 - "$APK" "$VERSION" "$EXPECTED_CERT" <<'PY' || exit 1
import hashlib, re, sys, zipfile
apk, want_ver, want_cert = sys.argv[1], sys.argv[2], sys.argv[3]
z = zipfile.ZipFile(apk)
man = z.read('AndroidManifest.xml').decode('utf-16-le', errors='ignore')
m = re.search(r'(2\.1\.1-alpha[0-9A-Za-z.\-]*|win-[0-9A-Za-z.\-]*)', man)
got = m.group(1) if m else '?'
certs = []
for n in z.namelist():
    if n.startswith('META-INF/') and n.upper().endswith('.RSA'):
        b = z.read(n)
        for mm in re.finditer(b'\x30\x82', b):
            s = mm.start()
            ln = (b[s+2] << 8) | b[s+3]
            if s + 4 + ln <= len(b) and b[s+4:s+6] == b'\x30\x82':
                certs.append(hashlib.sha256(b[s:s+4+ln]).hexdigest())
cert = certs[0] if certs else '?'
size = len(open(apk, 'rb').read())
print(f'versionName in manifest : {got}')
print(f'signature cert sha256   : {cert}')
print(f'size                    : {size} bytes')
print(f'sha256                  : {hashlib.sha256(open(apk,"rb").read()).hexdigest()}')
ok = True
if got != want_ver:
    print(f'ERROR version mismatch: manifest {got} != build.gradle {want_ver} (stale kernel output or wrong branch pushed)'); ok = False
if cert != want_cert:
    print('ERROR signing cert changed: this APK will not install over the existing app'); ok = False
sys.exit(0 if ok else 1)
PY

# ---------- copy to Download ----------
if [ -d "$DOWNLOAD_TO" ]; then
  cp "$APK" "$DOWNLOAD_TO/$APK_NAME" && say "copied to $DOWNLOAD_TO/$APK_NAME"
else
  echo "note: $DOWNLOAD_TO not available, APK left at $APK"
fi

# ---------- GitHub release ----------
if [ "$DO_RELEASE" = 1 ]; then
  say "publish release $TAG"
  BODY=$(mktemp)
  cat > "$BODY" <<EOF
{"tag_name":"$TAG","target_commitish":"main","name":"$TAG","prerelease":true,"draft":false,
 "body":"Fork ไทยของ MicMask Pro (อิงต้นฉบับ v$VERSION) — UI ไทยครบ, ตั้งค่าแยกตามเสียง, คลังโมเดล 52 เสียง, แพ็กเกจ com.taocrypt.micmask.profiles, ติดตั้งทับตัวเดิมได้ (ลายเซ็นเดิม)"}
EOF
  REL=$(curl -s -X POST -H "Authorization: Bearer $GH_TOKEN" -H "Accept: application/vnd.github+json" \
        --data @"$BODY" "https://api.github.com/repos/${GH_REPO}/releases")
  RID=$(printf '%s' "$REL" | python3 -c 'import json,sys; d=json.load(sys.stdin); print(d.get("id",""))')
  if [ -z "$RID" ]; then
    MSG_ERR=$(printf '%s' "$REL" | python3 -c 'import json,sys; print(json.load(sys.stdin).get("message",""))')
    [ "$MSG_ERR" = "Validation Failed" ] || [ "$FORCE" = 1 ] && {
      RID=$(curl -s -H "Authorization: Bearer $GH_TOKEN" "https://api.github.com/repos/${GH_REPO}/releases/tags/$TAG" |
            python3 -c 'import json,sys; print(json.load(sys.stdin).get("id",""))')
      echo "release exists, reusing id $RID"
    }
    [ -n "$RID" ] || die "release create failed: $(printf '%s' "$REL" | head -c 300)"
  fi
  if [ "$FORCE" = 1 ]; then
    for aid in $(curl -s -H "Authorization: Bearer $GH_TOKEN" "https://api.github.com/repos/${GH_REPO}/releases/$RID/assets" |
                 python3 -c 'import json,sys; [print(a["id"]) for a in json.load(sys.stdin) if a.get("name")=="'$APK_NAME'"]'); do
      curl -s -o /dev/null -X DELETE -H "Authorization: Bearer $GH_TOKEN" "https://api.github.com/repos/${GH_REPO}/releases/assets/$aid"
      echo "deleted old asset $aid"
    done
  fi
  UP=$(curl -s -X POST -H "Authorization: Bearer $GH_TOKEN" -H "Content-Type: application/vnd.android.package-archive" \
       --data-binary @"$APK" "https://uploads.github.com/repos/${GH_REPO}/releases/$RID/assets?name=$APK_NAME")
  printf '%s' "$UP" | python3 -c 'import json,sys; d=json.load(sys.stdin); print(d.get("state"), d.get("size"), d.get("browser_download_url") or d.get("message"))'
  rm -f "$BODY"
fi

say "done: $APK"
