#!/bin/bash
set -euxo pipefail

export DEBIAN_FRONTEND=noninteractive
apt-get update -qq
apt-get install -y -qq openjdk-17-jdk git curl unzip zip >/dev/null

export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
export PATH="$JAVA_HOME/bin:$PATH"
export ANDROID_HOME=/kaggle/working/android-sdk
export ANDROID_SDK_ROOT="$ANDROID_HOME"

mkdir -p "$ANDROID_HOME/cmdline-tools"
if [ ! -x "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" ]; then
  cd /kaggle/working
  curl -sSLo cmdline-tools.zip https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip
  unzip -q cmdline-tools.zip -d "$ANDROID_HOME/cmdline-tools"
  if [ -d "$ANDROID_HOME/cmdline-tools/cmdline-tools" ]; then
    mv "$ANDROID_HOME/cmdline-tools/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"
  fi
fi

yes | "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$ANDROID_HOME" --licenses >/dev/null 2>&1 || true
yes | "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$ANDROID_HOME" "platform-tools" || true
yes | "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$ANDROID_HOME" "platforms;android-37.0" "build-tools;37.0.0" "ndk;28.2.13676358" "cmake;3.22.1" || true
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$ANDROID_HOME" --list_installed || true

cd /kaggle/working
rm -rf micmask
git clone --depth 1 https://github.com/hunterklewan/MicMask-Pro-TH.git micmask
cd micmask
echo "sdk.dir=$ANDROID_HOME" > local.properties
chmod +x gradlew

./gradlew --no-daemon --stacktrace :app:assembleDebug

BT="$ANDROID_HOME/build-tools/37.0.0"
KS=/kaggle/working/micmask-test.keystore
"$BT/zipalign" -f 4 app/build/outputs/apk/debug/app-debug.apk /kaggle/working/aligned.apk
"$BT/apksigner" sign --ks "$KS" --ks-key-alias micmask \
  --ks-pass pass:micmasktest --key-pass pass:micmasktest \
  --out /kaggle/working/MicMask-Pro-TH.apk /kaggle/working/aligned.apk
ls -lh /kaggle/working/MicMask-Pro-TH.apk
echo "BUILD_DONE"
