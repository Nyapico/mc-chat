#!/usr/bin/env bash
# domchat のビルド（Gradle 不使用。mining/build.sh と同じ作り）
#
# 使い方:
#   bash build.sh
#
# 出力:
#   dist/domchat-proxy-<version>.jar    ← Velocity（proxy）へ入れる
#   dist/domchat-bukkit-<version>.jar   ← hub / main / sigen へ入れる
#   version は domchat-bukkit/src/main/resources/plugin.yml から読む
#
# 必要なもの:
#   - JDK 21 以上（javac / jar）
#   - paper-api / adventure 一式（バックエンド側）
#   - velocity.jar（proxy 側）。18MB あるのでリポジトリには入れていない。
#     本番から取ってきたものを /opt/minecraft/libs/velocity-4.0.0.jar に置いてある:
#       rsync -e ssh host:/var/lib/pterodactyl/volumes/<server-id>/velocity.jar \
#             /opt/minecraft/libs/velocity-4.0.0.jar
set -e

ROOT="$(cd "$(dirname "$0")" && pwd)"
BUKKIT="$ROOT/domchat-bukkit"
PROXY="$ROOT/domchat-proxy"
OUT="$ROOT/build"
DIST="$ROOT/dist"

# plugin.yml は CRLF で保存されることがある。CR が混ざるとファイル名が壊れる
VERSION="$(grep -E '^version:' "$BUKKIT/src/main/resources/plugin.yml" | head -1 | tr -d '\r' | awk '{print $2}')"
[ -n "$VERSION" ] || { echo "plugin.yml から version を読めませんでした" >&2; exit 1; }

# velocity-plugin.json 側の version がずれていると、proxy の表示だけ古いままになる
grep -q "\"version\": \"$VERSION\"" "$PROXY/src/main/resources/velocity-plugin.json" \
  || { echo "velocity-plugin.json の version が plugin.yml($VERSION) と違います" >&2; exit 1; }

# --- バックエンド側の依存 jar ------------------------------------------------
CP=""
add_dir() {
  [ -d "$1" ] || return 0
  for j in "$1"/*.jar; do
    [ -e "$j" ] || continue
    CP="$CP:$j"
  done
}
add_dir "${LIBS:-}"
add_dir "$ROOT/libs"
add_dir "$ROOT/../NationSystem/libs"
# Towny / TownyChat は main 側の町・国チャンネルを読むのに要る（1.1.0〜）。
# 本番から取ってきたものを置いてある
add_dir "/opt/minecraft/libs"

# paper-api の Material 等は guava の型に依存する。無いとコンパイルが落ちる
case "$CP" in
  *guava*) ;;
  *)
    GUAVA="$(find "$HOME/.gradle/caches" /opt/minecraft/libraries -iname 'guava-*-jre.jar' 2>/dev/null | sort -V | tail -1)"
    [ -n "$GUAVA" ] && CP="$CP:$GUAVA"
    ;;
esac
CP="${CP#:}"

case "$CP" in
  *paper-api*) ;;
  *) echo "paper-api が見つかりません。libs/ に置くか LIBS を指定してください" >&2; exit 1 ;;
esac

# --- proxy 側の依存 jar ------------------------------------------------------
VELOCITY="${VELOCITY_JAR:-}"
if [ -z "$VELOCITY" ]; then
  for cand in /opt/minecraft/libs/velocity-*.jar "$ROOT"/libs/velocity*.jar; do
    [ -e "$cand" ] && VELOCITY="$cand" && break
  done
fi
[ -n "$VELOCITY" ] && [ -e "$VELOCITY" ] \
  || { echo "velocity.jar が見つかりません。VELOCITY_JAR を指定してください" >&2; exit 1; }

# --- ビルド ------------------------------------------------------------------
rm -rf "$OUT"
mkdir -p "$OUT/bukkit" "$OUT/proxy" "$DIST"
echo "== version: $VERSION"

build_module() {
  name="$1"; src="$2"; res="$3"; classes="$4"; classpath="$5"
  echo "== compile: $name"
  find "$src" -name '*.java' > "$OUT/$name-sources.txt"
  compiler="${JAVA_HOME:+$JAVA_HOME/bin/}javac"
  # Velocity 4.0.0 actual API requires Java 25 to read; output remains --release 21.
  if [ "$name" = proxy ] && [ -n "${DOMCHAT_PROXY_JAVAC:-}" ]; then
    compiler="$DOMCHAT_PROXY_JAVAC"
  fi
  "$compiler" -proc:none -nowarn -encoding UTF-8 --release 21 -cp "$classpath" -d "$classes" @"$OUT/$name-sources.txt"
  cp -r "$res/." "$classes/"
  jar_path="$DIST/domchat-$name-$VERSION.jar"
  rm -f "$jar_path"
  (cd "$classes" && jar --create --file "$jar_path" .)
  echo "== built: $jar_path"
}

build_module bukkit "$BUKKIT/src/main/java" "$BUKKIT/src/main/resources" "$OUT/bukkit" "$CP"
build_module proxy  "$PROXY/src/main/java"  "$PROXY/src/main/resources"  "$OUT/proxy"  "$VELOCITY"

# velocity-plugin.json が jar 直下に無いと proxy がプラグインとして認識しない
unzip -l "$DIST/domchat-proxy-$VERSION.jar" | grep -qE ' velocity-plugin\.json$' \
  || { echo "velocity-plugin.json が jar 直下にありません" >&2; exit 1; }

echo "OK"
