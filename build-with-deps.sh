#!/bin/zsh
# android-file-sync 构建环境（依赖统一在 /Volumes/gnosis-apfs/work-ondisk/deps 下）
export JAVA_HOME="/Volumes/gnosis-apfs/work-ondisk/deps/jdk/jdk-17.0.20.1+1/Contents/Home"
export ANDROID_HOME="/Volumes/gnosis-apfs/work-ondisk/deps/android-sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export GRADLE_USER_HOME="/Volumes/gnosis-apfs/work-ondisk/deps/gradle-home"

cd "/Volumes/gnosis-apfs/work-ondisk/android-file-sync"
exec ./gradlew "$@"
