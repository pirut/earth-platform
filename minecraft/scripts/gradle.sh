#!/usr/bin/env bash
# Runs this project's Gradle wrapper (or, with EARTH_GRADLE_PROJECT=../fabric, the Fabric one) on
# JDK 21. Gradle runs on 21; the mod compiles for Minecraft 1.20.1 with a Java 17 toolchain, found
# through org.gradle.java.installations.paths when Homebrew's JDKs are installed.
set -euo pipefail
cd "$(dirname "$0")/.."
cd "${EARTH_GRADLE_PROJECT:-.}"
brew_jdk17=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home
brew_jdk21=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
if [[ -z "${JAVA_HOME:-}" ]]; then
  if [[ -x "$brew_jdk21/bin/java" ]]; then
    JAVA_HOME="$brew_jdk21"
  else
    JAVA_HOME="$(cd ../.toolchain/jdk21 && pwd)"
  fi
fi
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"
export GRADLE_USER_HOME="${GRADLE_USER_HOME:-$PWD/.gradle-home}"
gradle_props=()
installations=()
for jdk in "$brew_jdk17" "$brew_jdk21"; do [[ -x "$jdk/bin/java" ]] && installations+=("$jdk"); done
if (( ${#installations[@]} )); then
  gradle_props+=("-Dorg.gradle.java.installations.paths=$(IFS=,; echo "${installations[*]}")")
fi
# Java does not honor HTTPS_PROXY. Preserve the environment's managed proxy and CA trust.
if [[ -n "${https_proxy:-${HTTPS_PROXY:-}}" ]]; then
  read -r proxy_host proxy_port < <(python3 -c 'import os,urllib.parse; p=urllib.parse.urlparse(os.environ.get("https_proxy",os.environ.get("HTTPS_PROXY",""))); print(p.hostname,p.port or 80)')
  export GRADLE_OPTS="-Dhttp.proxyHost=$proxy_host -Dhttp.proxyPort=$proxy_port -Dhttps.proxyHost=$proxy_host -Dhttps.proxyPort=$proxy_port -Djavax.net.ssl.trustStore=/etc/ssl/certs/java/cacerts"
fi
# A fresh clone has no gradle-wrapper.jar (the *.jar ignore rule catches it). Then run the Gradle the
# wrapper names from the wrapper's own download cache, or an installed gradle.
gradle_cmd=(./gradlew)
if [[ ! -f gradle/wrapper/gradle-wrapper.jar ]]; then
  wanted=$(sed -n 's/^distributionUrl=.*gradle-\([0-9.]*\)-bin\.zip$/\1/p' gradle/wrapper/gradle-wrapper.properties)
  cached=$(ls -d "${HOME}/.gradle/wrapper/dists/gradle-${wanted}-bin"/*/"gradle-${wanted}/bin/gradle" "$GRADLE_USER_HOME/wrapper/dists/gradle-${wanted}-bin"/*/"gradle-${wanted}/bin/gradle" 2>/dev/null | head -n 1 || true)
  if [[ -n "$cached" ]]; then gradle_cmd=("$cached"); else gradle_cmd=(gradle); fi
fi
exec "${gradle_cmd[@]}" --no-daemon --console=plain ${gradle_props[@]+"${gradle_props[@]}"} "$@"
