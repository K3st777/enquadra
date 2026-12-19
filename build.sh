#!/bin/bash
set -e
export JAVA_HOME=$HOME/workspace/tools/android/jdk-17.0.21.1+2
export PATH=$JAVA_HOME/bin:$PATH
SDK=$HOME/workspace/tools/android/sdk
BT=$SDK/build-tools/34.0.0
AJ=$SDK/platforms/android-34/android.jar
cd $HOME/workspace/framed-clone
rm -rf build && mkdir -p build/classes build/dex
$BT/aapt2 link -o build/base.apk -I $AJ --manifest AndroidManifest.xml --min-sdk-version 26 --target-sdk-version 34 --version-code 2 --version-name 1.1
find src -name '*.java' > build/sources.txt
javac -encoding UTF-8 -source 17 -target 17 -cp $AJ -d build/classes @build/sources.txt
$BT/d8 --lib $AJ --min-api 26 --output build/dex $(find build/classes -name '*.class')
cd build/dex && zip -q ../base.apk classes.dex && cd ../..
$BT/zipalign -f -p 4 build/base.apk build/aligned.apk
if [ ! -f debug.keystore ]; then keytool -genkeypair -keystore debug.keystore -storepass android -keypass android -alias debug -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Framed Clone Debug,O=Luiz,C=BR" >/dev/null 2>&1; fi
$BT/apksigner sign --ks debug.keystore --ks-pass pass:android --key-pass pass:android --out framed-clone.apk build/aligned.apk
$BT/apksigner verify --verbose framed-clone.apk
$BT/aapt2 dump badging framed-clone.apk | head -8
ls -la framed-clone.apk
