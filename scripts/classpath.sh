# Sourced by the run scripts: sets JAVA_HOME, JAVA, MVN and CP (compiles first).
if [ -z "$JAVA_HOME" ] && [ -x /usr/lib/jvm/java-21-openjdk-amd64/bin/javac ]; then
  export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
fi
JAVA="${JAVA_HOME:+$JAVA_HOME/bin/}java"
MVN="$(command -v mvn || echo "$HOME/.m2/wrapper/dists/apache-maven-3.10.0/dae9a06d/bin/mvn")"
"$MVN" -q compile dependency:build-classpath -Dmdep.outputFile=target/classpath.txt
CP="$PWD/target/classes:$(cat target/classpath.txt)"
