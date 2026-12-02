#!/bin/sh
# Run the CLI from the source tree.
# Usage: scripts/run-cli.sh agent start | scripts/run-cli.sh status
set -e
cd "$(dirname "$0")/.."
. scripts/classpath.sh
exec "$JAVA" -cp "$CP" com.keyring.cli.Main "$@"
