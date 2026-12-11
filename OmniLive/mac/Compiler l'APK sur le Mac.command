#!/bin/bash
# Compile Omni Live (APK Android) directement sur le Mac, sans Android Studio.
# Télécharge une fois : JDK 17, outils Android (SDK 35) et Gradle (~1,5 Go) dans ./.outils
set -e
cd "$(dirname "$0")/.."
exec > >(tee "$(pwd)/compilation-apk.log") 2>&1
T="$(pwd)/.outils"; mkdir -p "$T"
ARCH=$(uname -m); [ "$ARCH" = "arm64" ] && JARCH=aarch64 || JARCH=x64

if [ ! -d "$T/jdk" ]; then
  echo "==> JDK 17"
  curl -L "https://api.adoptium.net/v3/binary/latest/17/ga/mac/$JARCH/jdk/hotspot/normal/eclipse" -o "$T/jdk.tgz"
  mkdir -p "$T/jdk" && tar xzf "$T/jdk.tgz" -C "$T/jdk" --strip-components=1 && rm "$T/jdk.tgz"
fi
export JAVA_HOME="$T/jdk/Contents/Home"; export PATH="$JAVA_HOME/bin:$PATH"

if [ ! -d "$T/sdk/cmdline-tools/latest" ]; then
  echo "==> Outils Android"
  curl -L https://dl.google.com/android/repository/commandlinetools-mac-11076708_latest.zip -o "$T/clt.zip"
  mkdir -p "$T/sdk/cmdline-tools" && unzip -q "$T/clt.zip" -d "$T/sdk/cmdline-tools" \
    && mv "$T/sdk/cmdline-tools/cmdline-tools" "$T/sdk/cmdline-tools/latest" && rm "$T/clt.zip"
fi
export ANDROID_HOME="$T/sdk"
yes | "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --licenses >/dev/null
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" "platforms;android-35" "build-tools;35.0.0" "platform-tools"
echo "sdk.dir=$ANDROID_HOME" > local.properties

echo "==> Compilation"
./gradlew --no-daemon assembleRelease
mkdir -p APK && cp app/build/outputs/apk/release/*.apk APK/
echo; echo "TERMINÉ : $(pwd)/APK"; open APK
