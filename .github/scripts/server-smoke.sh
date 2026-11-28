#!/usr/bin/env bash
# Boots a Minecraft 1.20.1 dedicated server with an Earth Platform jar in a new Earth world, stops it
# once it is up, and fails on any sign the mod did not load cleanly: a mixin, linkage or class error,
# an exception or crash, no "Done (" line, or an unclean stop. With -Dearthplatform.auditMixins=true
# the mod also has Mixin force-load every class a mixin targets once the server is up (see
# EarthPlatformMod.auditMixins), and the boot fails without "Earth Platform mixin audit passed".
# Used by ci.yml and by hand.
# Usage: server-smoke.sh forge|neoforge|fabric <earthplatform jar> <empty work dir>
# Environment: JAVA (a Java 17 binary; default java), SMOKE_TIMEOUT (seconds to wait for "Done (",
# default 900). Every download is checked by SHA-256.
set -euo pipefail
loader=$1
jar=$(cd "$(dirname "$2")" && pwd)/$(basename "$2")
dir=$3
java=${JAVA:-java}
timeout=${SMOKE_TIMEOUT:-900}
audit=-Dearthplatform.auditMixins=true
audited='Earth Platform mixin audit passed'
mkdir -p "$dir" && cd "$dir"

fetch() { # url file sha256
  curl -fsSLo "$2" "$1"
  echo "$3  $2" | shasum -a 256 -c - > /dev/null || { echo "::error::$2 does not have SHA-256 $3"; exit 1; }
}
case "$loader" in
  forge)
    fetch https://maven.minecraftforge.net/net/minecraftforge/forge/1.20.1-47.4.29/forge-1.20.1-47.4.29-installer.jar \
      installer.jar a60f4e219abc6ae5ab5c9c0458741fbb8aba15deaf444810ff61bf3e94e907f4
    "$java" -jar installer.jar --installServer > install.log 2>&1 || { tail -20 install.log; exit 1; }
    launch=("$java" @user_jvm_args.txt @libraries/net/minecraftforge/forge/1.20.1-47.4.29/unix_args.txt) ;;
  neoforge)
    # NeoForge's 1.20.1 line still publishes as net.neoforged:forge.
    fetch https://maven.neoforged.net/releases/net/neoforged/forge/1.20.1-47.1.106/forge-1.20.1-47.1.106-installer.jar \
      installer.jar c1ea1c3be532c4444004efd7f9cc71e1590d010ff44845b93effba61e3bd1526
    "$java" -jar installer.jar --installServer > install.log 2>&1 || { tail -20 install.log; exit 1; }
    launch=("$java" @user_jvm_args.txt @libraries/net/neoforged/forge/1.20.1-47.1.106/unix_args.txt) ;;
  fabric)
    fetch https://meta.fabricmc.net/v2/versions/loader/1.20.1/0.16.14/1.0.1/server/jar \
      fabric-server-launch.jar f62f757ddfe202c4b9ca4d4e2032346be7835eb518ef44d14ad97a175a87ddb2
    mkdir -p mods
    fetch https://cdn.modrinth.com/data/P7dR8mSH/versions/rvI2dfzR/fabric-api-0.92.12%2B1.20.1.jar \
      mods/fabric-api-0.92.12+1.20.1.jar 4197ff4fbdac13cffccd267c1bc59e9fbabb2b5683a9d5f8023f4b5ea16a1c1e
    launch=("$java" -Xmx3G "$audit" -jar fabric-server-launch.jar) ;;
  *) echo "usage: server-smoke.sh forge|neoforge|fabric <jar> <dir>" >&2; exit 2 ;;
esac
[ "$loader" = fabric ] || printf -- '-Xmx3G\n%s\n' "$audit" >> user_jvm_args.txt
mkdir -p mods && cp "$jar" mods/
echo eula=true > eula.txt
printf 'online-mode=false\nlevel-type=earthplatform\\:earth\nserver-port=%s\nspawn-protection=0\nsync-chunk-writes=false\n' \
  "${SMOKE_PORT:-25599}" > server.properties

rm -f console; mkfifo console
"${launch[@]}" --nogui < console > server.log 2>&1 &
pid=$!
exec 3> console # holds the server's stdin open until "stop" goes in
start=$SECONDS
# Forge and Fabric log "Done (" before their server-started events, where the audit runs.
until grep -q 'Done (' server.log && grep -qF "$audited" server.log; do
  if ! kill -0 "$pid" 2> /dev/null; then echo "::error::$loader server exited before it was up"; tail -60 server.log; exit 1; fi
  if (( SECONDS - start > timeout )); then echo "::error::$loader server not up after ${timeout}s"; kill "$pid"; tail -60 server.log; exit 1; fi
  sleep 2
done
echo stop >&3
stopped=0
for _ in $(seq 1 120); do kill -0 "$pid" 2> /dev/null || { stopped=1; break; }; sleep 1; done
if (( ! stopped )); then echo "::error::$loader server did not stop"; kill -9 "$pid"; exit 1; fi
wait "$pid" && status=0 || status=$?
exec 3>&-

grep -E 'Done \(' server.log
grep -F "$audited" server.log || { echo "::error::$loader server did not pass the mixin audit"; exit 1; }
grep -E 'earthplatform|Earth Platform' server.log | head -5 || true
# Anything that means a mixin, class or linkage failed, or that something threw.
bad='Mixin (apply|transformation|prepare).*failed|MixinApplyError|InvalidInjectionException|InvalidMixinException|InjectionError|MixinTargetAlreadyLoadedException|Critical injection failure|NoSuchMethodError|NoSuchFieldError|NoClassDefFoundError|ClassNotFoundException|AbstractMethodError|IncompatibleClassChangeError|LinkageError|Exception in thread|Encountered an unexpected exception|---- Minecraft Crash Report|/FATAL\]|\[mixin/(WARN|ERROR)\]|Mixin.*(WARN|ERROR)|mixin\.audit.*(WARN|ERROR)|(WARN|ERROR).*mixin\.audit|Could not force-load'
if grep -nE "$bad" server.log; then echo "::error::$loader server log has the errors above"; exit 1; fi
if grep -nE '/ERROR\]' server.log | grep -i earthplatform; then echo "::error::$loader server logged Earth Platform errors"; exit 1; fi
if (( status != 0 )); then echo "::error::$loader server exited with $status"; exit 1; fi
echo "$loader: Earth Platform server booted an Earth world in $((SECONDS - start))s and stopped cleanly."
