#!/bin/sh
# Copyright 2015 the original author or authors.
# Licensed under the Apache License, Version 2.0.
# https://www.apache.org/licenses/LICENSE-2.0
# SPDX-License-Identifier: Apache-2.0

# Resolve symlinks so the wrapper also works outside the project directory.
app_path=$0
while [ -h "$app_path" ]; do
    app_dir=$(cd -P "$(dirname "$app_path")" >/dev/null 2>&1 && pwd) || exit 1
    link=$(ls -ld "$app_path")
    link=${link#*' -> '}
    case "$link" in
        /*) app_path=$link ;;
        *) app_path=$app_dir/$link ;;
    esac
done
APP_HOME=$(cd -P "$(dirname "$app_path")" >/dev/null 2>&1 && pwd) || exit 1
GRADLE_USER_HOME=$APP_HOME/.tools/gradle-home
export GRADLE_USER_HOME

if [ -n "$JAVA_HOME" ]; then
    JAVACMD=$JAVA_HOME/bin/java
    if [ ! -x "$JAVACMD" ]; then
        printf '%s\n' 'ERROR: JAVA_HOME does not contain an executable bin/java.' >&2
        exit 1
    fi
else
    JAVACMD=java
    if ! command -v "$JAVACMD" >/dev/null 2>&1; then
        printf '%s\n' 'ERROR: Set JAVA_HOME to a JDK 17 installation.' >&2
        exit 1
    fi
fi

# Preserve argument boundaries while parsing the customary JVM option variables.
DEFAULT_JVM_OPTS='"-Xmx64m" "-Xms64m"'
set -- '-Dorg.gradle.appname=gradlew' -classpath "$APP_HOME/gradle/wrapper/gradle-wrapper.jar" org.gradle.wrapper.GradleWrapperMain "$@"
if ! command -v xargs >/dev/null 2>&1; then
    printf '%s\n' 'ERROR: xargs is required by the Gradle wrapper.' >&2
    exit 1
fi
eval "set -- $(
    printf '%s\n' "$DEFAULT_JVM_OPTS $JAVA_OPTS $GRADLE_OPTS" |
        xargs -n1 |
        sed 's~[^-[:alnum:]+,./:=@_]~\\&~g;' |
        tr '\n' ' '
)" '"$@"'
exec "$JAVACMD" "$@"
