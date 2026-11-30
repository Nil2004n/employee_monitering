#!/bin/sh
# Build the repeatable Linux development distribution into dist/.
# Output: dist/xyz-agent-<version>-linux-x86_64/{bin,lib,conf,README.txt}
# Dev-only: needs a Java 21+ JRE to run (JDK 21 to rebuild), Linux x86_64,
# no services/installer/signing. Never ships credentials.
set -e
cd "$(dirname "$0")/.."
if [ -z "$JAVA_HOME" ] && [ -x /usr/lib/jvm/java-21-openjdk-amd64/bin/javac ]; then
  export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
fi
MVN="$HOME/.m2/wrapper/dists/apache-maven-3.10.0/dae9a06d/bin/mvn"
VERSION=$(awk '/<artifactId>xyz-agent<\/artifactId>/{f=1} f && /<version>/{gsub(/.*<version>|<\/version>.*/, ""); print; exit}' pom.xml)
FXV=$(grep -m1 '<javafx.version>' pom.xml | sed 's/.*<javafx.version>\(.*\)<\/javafx.version>.*/\1/')
ART="target/xyz-agent-${VERSION}.jar"
"$MVN" -q -DskipTests package
DIST="dist/xyz-agent-${VERSION}-linux-x86_64"
rm -rf "$DIST"
mkdir -p "$DIST/bin" "$DIST/lib" "$DIST/conf"
cp "$ART" "$DIST/lib/xyz-agent.jar"
M2="$HOME/.m2/repository/org/openjfx"
cp "$M2/javafx-base/$FXV/javafx-base-${FXV}-linux.jar" "$DIST/lib/"
cp "$M2/javafx-graphics/$FXV/javafx-graphics-${FXV}-linux.jar" "$DIST/lib/"
cp "$M2/javafx-controls/$FXV/javafx-controls-${FXV}-linux.jar" "$DIST/lib/"
cp config/xyz.sample.properties "$DIST/conf/"

cat > "$DIST/bin/xyz" <<'EOF'
#!/bin/sh
# xyz CLI launcher. Forwards all arguments. Needs Java 21+ on PATH (or JAVA_HOME).
APP_HOME="$(cd "$(dirname "$0")/.." && pwd)"
if [ -n "$JAVA_HOME" ] && [ -x "$JAVA_HOME/bin/java" ]; then
  JAVA="$JAVA_HOME/bin/java"
else
  JAVA=java
fi
MAJOR=$("$JAVA" -version 2>&1 | head -1 | grep -o '"[0-9]*' | tr -d '"')
if [ -z "$MAJOR" ] || [ "$MAJOR" -lt 21 ]; then
  echo "error: xyz needs Java 21+ (found: $("$JAVA" -version 2>&1 | head -1))" >&2
  exit 1
fi
exec "$JAVA" ${JAVA_OPTS:-} -jar "$APP_HOME/lib/xyz-agent.jar" "$@"
EOF

cat > "$DIST/bin/xyz-ui" <<EOF
#!/bin/sh
# xyz JavaFX launcher. Needs Java 21+ and a display (X11). Linux x86_64 only.
APP_HOME="\$(cd "\$(dirname "\$0")/.." && pwd)"
if [ -n "\$JAVA_HOME" ] && [ -x "\$JAVA_HOME/bin/java" ]; then
  JAVA="\$JAVA_HOME/bin/java"
else
  JAVA=java
fi
MAJOR=\$("\$JAVA" -version 2>&1 | head -1 | grep -o '"[0-9]*' | tr -d '"')
if [ -z "\$MAJOR" ] || [ "\$MAJOR" -lt 21 ]; then
  echo "error: xyz needs Java 21+ (found: \$("\$JAVA" -version 2>&1 | head -1))" >&2
  exit 1
fi
MP="\$APP_HOME/lib/javafx-base-${FXV}-linux.jar:\$APP_HOME/lib/javafx-graphics-${FXV}-linux.jar:\$APP_HOME/lib/javafx-controls-${FXV}-linux.jar"
exec "\$JAVA" \${JAVA_OPTS:-} --enable-native-access=javafx.graphics --module-path "\$MP" --add-modules javafx.controls,javafx.graphics,javafx.base -cp "\$APP_HOME/lib/xyz-agent.jar" com.xyz.ui.MainApp "\$@"
EOF
chmod +x "$DIST/bin/xyz" "$DIST/bin/xyz-ui"

cat > "$DIST/README.txt" <<EOF
xyz agent ${VERSION} - Linux x86_64 development distribution (NOT a production installer).

Requirements: Java 21+ JRE on PATH (or JAVA_HOME), Linux x86_64, X11 display for xyz-ui.
Rebuild from source with a full JDK 21: see the repository README.

Layout:
  bin/xyz        CLI launcher (forwards all arguments to the agent jar)
  bin/xyz-ui     JavaFX launcher (module path bundled in lib/)
  lib/           agent jar + JavaFX runtime jars (Linux only)
  conf/          xyz.sample.properties (copy to ~/.xyz-agent/xyz.properties, never commit secrets)

State (unchanged from source runs):
  ~/.xyz-agent/ (override with XYZ_HOME or -Dxyz.home): session.json, outbox/,
  telemetry/, screenshots/, auth.json (only with auth.persist-tokens=true).

No credentials are shipped. Phase 2 owns services, packaging for other OSes,
signing, and updates.
EOF

echo "dist ready: $DIST"
ls "$DIST" "$DIST/bin" "$DIST/lib"
