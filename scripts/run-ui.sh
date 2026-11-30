#!/bin/sh
# Run the Phase 1 JavaFX UI (Linux; module path required for JavaFX).
set -e
cd "$(dirname "$0")/.."
# JDK 21+: the default java on this box may be a JRE without javac.
if [ -z "$JAVA_HOME" ] && [ -x /usr/lib/jvm/java-21-openjdk-amd64/bin/javac ]; then
  export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
fi
MVN="$HOME/.m2/wrapper/dists/apache-maven-3.10.0/dae9a06d/bin/mvn"
"$MVN" -q compile dependency:build-classpath -Dmdep.outputFile=/tmp/xyz-cp.txt
CP="target/classes:$(cat /tmp/xyz-cp.txt)"
java --enable-native-access=javafx.graphics --module-path "$CP" --add-modules javafx.controls,javafx.graphics,javafx.base \
  -cp "$CP" com.xyz.ui.MainApp "$@"
