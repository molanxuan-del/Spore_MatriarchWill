#!/bin/sh
# Source-only checkout. Bootstrap the pinned local distribution without a wrapper JAR.
set -eu
APP_HOME=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd -P)
exec node "$APP_HOME/build-source.cjs" "$@"
