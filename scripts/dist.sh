#!/bin/sh
# Build the Linux/macOS development package (see scripts/Package.java).
# On Windows run:  java scripts\Package.java
set -e
cd "$(dirname "$0")/.."
if [ -z "$JAVA_HOME" ] && [ -x /usr/lib/jvm/java-21-openjdk-amd64/bin/javac ]; then
  export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
fi
exec "${JAVA_HOME:+$JAVA_HOME/bin/}java" scripts/Package.java
