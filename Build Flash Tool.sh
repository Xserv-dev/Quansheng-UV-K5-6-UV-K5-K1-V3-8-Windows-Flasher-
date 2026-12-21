#!/bin/sh
set -eu

APP_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
CLASSES_DIR="$APP_DIR/build/classes"
JAR_FILE="$APP_DIR/build/uv-k5-firmware-flasher.jar"

for tool in javac jar; do
    if ! command -v "$tool" >/dev/null 2>&1; then
        echo "A JDK 17 or newer is required to build the Java application ($tool not found)." >&2
        exit 1
    fi
done

for dependency in jSerialComm-2.11.4.jar gson-2.13.2.jar; do
    if [ ! -f "$APP_DIR/lib/$dependency" ]; then
        echo "Missing dependency: $APP_DIR/lib/$dependency" >&2
        exit 1
    fi
done

if [ ! -f "$APP_DIR/../f4hwn.bin" ]; then
    echo "Missing bundled firmware: $APP_DIR/../f4hwn.bin" >&2
    exit 1
fi

mkdir -p "$CLASSES_DIR/firmware"
cp "$APP_DIR/../f4hwn.bin" "$CLASSES_DIR/firmware/f4hwn.bin"

if ! javac --release 17 -encoding UTF-8 \
    -cp "$APP_DIR/lib/*" \
    -sourcepath "$APP_DIR/src/main/java" \
    -d "$CLASSES_DIR" \
    "$APP_DIR/src/main/java/com/quansheng/flasher/FlashToolApp.java" \
    "$APP_DIR/src/main/java/com/quansheng/flasher/SelfTest.java"; then
    echo "Java compilation failed." >&2
    exit 1
fi

if ! jar --create --file "$JAR_FILE" \
    --main-class com.quansheng.flasher.FlashToolApp \
    -C "$CLASSES_DIR" .; then
    echo "Could not package the Java application." >&2
    exit 1
fi

echo "Built $JAR_FILE"
