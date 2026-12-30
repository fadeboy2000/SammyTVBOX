#!/bin/bash
set -eu
root=$(pwd)
dir=$(mktemp -d)
trap 'rm -rf "$dir"' EXIT
sdk="$ANDROID_HOME"
bt=$(find "$sdk/build-tools" -maxdepth 1 -type d -name '[0-9]*' | sort -V |tail -1)
android=$(find "$sdk/platforms" -name android.jar |sort -V |tail -1)
cd "$dir"
cat > AndroidManifest.xml <<'EOF'
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="lab.screentest">
 <uses-sdk android:minSdkVersion="28" android:targetSdkVersion="30"/>
 <application android:label="Lab probe" android:allowBackup="false"/>
 <instrumentation android:name=".Probe" android:targetPackage="lab.screentest"/>
</manifest>
EOF
javac --release 8 -encoding UTF-8 -cp "$android" -d . "$root/tools/box5max/Probe.java"
"$bt/d8" --min-api 28 --lib "$android" --output . lab/screentest/Probe.class
"$bt/aapt" package -f -M AndroidManifest.xml -I "$android" -F base.apk
zip -q base.apk classes.dex
"$bt/zipalign" -f 4 base.apk aligned.apk
keytool -genkeypair -alias local -keyalg RSA -keystore adhoc.jks -storepass ephemeral -keypass ephemeral -dname CN=Lab -validity 2
"$bt/apksigner" sign --ks adhoc.jks --ks-pass pass:ephemeral --out "$root/probe.apk" aligned.apk
