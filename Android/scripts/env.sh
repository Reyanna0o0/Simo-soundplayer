#!/usr/bin/env bash
# Source this file; every mutable development cache stays in this Android directory.
SIMO_ANDROID_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
export JAVA_HOME="$SIMO_ANDROID_ROOT/.toolchain/jdk/Contents/Home"
export ANDROID_HOME="$SIMO_ANDROID_ROOT/.toolchain/sdk"
export ANDROID_USER_HOME="$SIMO_ANDROID_ROOT/.toolchain/android-user"
export GRADLE_USER_HOME="$SIMO_ANDROID_ROOT/.toolchain/gradle-home"
export PYTHONPYCACHEPREFIX="$SIMO_ANDROID_ROOT/.toolchain/python-cache"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/23.0/bin:$SIMO_ANDROID_ROOT/.toolchain/gradle-8.13/bin:$PATH"
