# Points the build at the self-contained toolchain in .toolchain.nosync, if there is one.
# Otherwise it uses your own: JAVA_HOME (JDK 21) and ANDROID_HOME (Android SDK).
HERE="$(cd "$(dirname "${BASH_SOURCE[0]:-$0}")" && pwd)"
if [ -d "$HERE/.toolchain.nosync" ]; then
  export JAVA_HOME="$HERE/.toolchain.nosync/jdk/Contents/Home"
  export ANDROID_HOME="$HERE/.toolchain.nosync/sdk"
  export ANDROID_USER_HOME="$HERE/.toolchain.nosync/android-user"
  export GRADLE_USER_HOME="$HERE/.toolchain.nosync/gradle-home"
  export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$HERE/.toolchain.nosync/gradle/bin:$PATH"
fi
