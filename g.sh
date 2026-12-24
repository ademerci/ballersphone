#!/bin/sh
# Baut mit dem mitgelieferten JDK/Gradle, ohne Systeminstallation.
cd "$(dirname "$0")" || exit 1
JAVA_HOME="$(cygpath -m "$PWD"/.tools/jdk-25*)" exec ./.tools/gradle-9.9.4/bin/gradle "$@"
