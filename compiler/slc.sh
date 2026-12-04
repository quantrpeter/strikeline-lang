#!/bin/sh
# StrikeLine compiler launcher. Build first with: mvn package
exec java -jar "$(dirname "$0")/target/slc.jar" "$@"
