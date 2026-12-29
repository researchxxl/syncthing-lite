#!/bin/bash
set -eu
cd "$(dirname "$0")"
export PATH="${JAVA_HOME:?}/bin:${ANDROID_HOME:?}/build-tools/36.0.0:$PATH"
jar=$ANDROID_HOME/platforms/android-35/android.jar
apk=${SYNCTHING_FORK_APK:?Set the path to the ARM64 APK}
rm -rf out
mkdir -p out/{classes,lib/arm64-v8a,res/{layout,drawable,values}}
echo "8eebab610dfd6c3428aa7f1e8996c47e49c2006a8dd5782d6d3b9987ca0605b1  $apk"|sha256sum -c
unzip -op "$apk" lib/arm64-v8a/libsyncthingnative.so > out/lib/arm64-v8a/libsyncthingnative.so
cp ../main/res/layout/listview_file.xml out/res/layout/
cp ../main/res/mipmap-xxxhdpi/ic_launcher.png out/res/drawable/
cp ../main/res/drawable/ic_{folder,image,save}_black_24dp.xml out/res/drawable/
echo '<resources><string name="file_icon">Type</string></resources>' >out/res/values/strings.xml
cp Manifest.in out/AndroidManifest.xml
sed -i 's/package="net.syncthing.encrypted"/package="net.syncthing.encrypted.fixture"/;s/="\.Main"/="net.syncthing.encrypted.Main"/;s/encrypted.preview/encrypted.fixture.preview/;s/debuggable="false"/debuggable="true"/;s@</manifest>@<instrumentation android:name="net.syncthing.encrypted.Probe" android:targetPackage="net.syncthing.encrypted.fixture"/></manifest>@' out/AndroidManifest.xml

aapt2 compile --dir out/res -o out/res.zip
aapt2 link -o out/base.apk -I "$jar" --manifest out/AndroidManifest.xml --java out --custom-package net.syncthing.lite out/res.zip
javac -source 17 -target 17 -cp "$jar" -d out/classes java/net/syncthing/encrypted/*.java out/net/syncthing/lite/R.java java/net/syncthing/lite/adapters/FileRow.java test/Probe.java
d8 --min-api 30 --lib "$jar" --output out out/classes/net/syncthing/encrypted/*.class out/classes/net/syncthing/lite/{,adapters/}*.class
(cd out; zip -q base.apk classes.dex lib/arm64-v8a/libsyncthingnative.so)
zipalign -f 4 out/base.apk out/aligned.apk
keytool -genkeypair -keystore out/debug.jks -storepass android -alias fixture -keyalg RSA -dname CN=Fixture
apksigner sign --ks out/debug.jks --ks-pass pass:android --out out/fixture.apk out/aligned.apk
apksigner verify out/fixture.apk
