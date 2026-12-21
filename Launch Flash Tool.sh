#!/bin/sh
set -eu

APP_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
JAR_FILE="$APP_DIR/build/uv-k5-firmware-flasher.jar"

if ! command -v java >/dev/null 2>&1; then
    echo "Java 17 or newer is required. Install a Java runtime and try again." >&2
    exit 1
fi

JAVA_VERSION=$(java -version 2>&1 | sed -n '1s/.*version "\([^"]*\)".*/\1/p')
case "$JAVA_VERSION" in
    1.*) JAVA_MAJOR=$(printf '%s\n' "$JAVA_VERSION" | cut -d. -f2) ;;
    *) JAVA_MAJOR=${JAVA_VERSION%%.*} ;;
esac
case "$JAVA_MAJOR" in
    ''|*[!0-9]*)
        echo "Could not determine the Java version. Java 17 or newer is required." >&2
        exit 1
        ;;
esac
if [ "$JAVA_MAJOR" -lt 17 ]; then
    echo "Java 17 or newer is required; found Java $JAVA_VERSION." >&2
    exit 1
fi

if [ ! -f "$JAR_FILE" ]; then
    for tool in javac jar; do
        if ! command -v "$tool" >/dev/null 2>&1; then
            echo "A JDK 17 or newer is required to build the missing application JAR ($tool not found)." >&2
            exit 1
        fi
    done
    if [ ! -f "$APP_DIR/../f4hwn.bin" ]; then
        echo "Missing bundled firmware: $APP_DIR/../f4hwn.bin" >&2
        exit 1
    fi
    for dependency in jSerialComm-2.11.4.jar gson-2.13.2.jar; do
        if [ ! -f "$APP_DIR/lib/$dependency" ]; then
            echo "Missing dependency: $APP_DIR/lib/$dependency" >&2
            exit 1
        fi
    done

    mkdir -p "$APP_DIR/build/classes/firmware"
    cp "$APP_DIR/../f4hwn.bin" "$APP_DIR/build/classes/firmware/f4hwn.bin"
    javac --release 17 -encoding UTF-8 \
        -cp "$APP_DIR/lib/*" \
        -sourcepath "$APP_DIR/src/main/java" \
        -d "$APP_DIR/build/classes" \
        "$APP_DIR/src/main/java/com/quansheng/flasher/FlashToolApp.java" \
        "$APP_DIR/src/main/java/com/quansheng/flasher/SelfTest.java"
    jar --create --file "$JAR_FILE" \
        --main-class com.quansheng.flasher.FlashToolApp \
        -C "$APP_DIR/build/classes" .
fi

exec java -cp "$JAR_FILE:$APP_DIR/lib/*" com.quansheng.flasher.FlashToolApp
