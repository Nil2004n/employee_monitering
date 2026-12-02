#!/bin/sh
# Run the JavaFX UI from the source tree (a client of the background agent).
set -e
cd "$(dirname "$0")/.."
. scripts/classpath.sh
exec "$JAVA" --enable-native-access=javafx.graphics --module-path "$CP" \
  --add-modules javafx.controls,javafx.graphics,javafx.base \
  -cp "$CP" com.keyring.ui.MainApp "$@"
