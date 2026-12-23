#!/bin/sh

##############################################################################
#
#   Gradle start up script for POSIX / Linux / macOS
#
##############################################################################

APP_HOME=$( cd -P "${0%/*}" > /dev/null 2>&1 && pwd -P ) || exit 1
CLASSPATH="$APP_HOME/gradle/wrapper/gradle-wrapper.jar"

# Check Java
if [ -n "$JAVA_HOME" ] ; then
    if [ -x "$JAVA_HOME/jre/sh/java" ] ; then
        JAVACMD="$JAVA_HOME/jre/sh/java"
    else
        JAVACMD="$JAVA_HOME/bin/java"
    fi
    if [ ! -x "$JAVACMD" ] ; then
        echo "ERROR: JAVA_HOME is set to an invalid directory: $JAVA_HOME" >&2
        exit 1
    fi
else
    JAVACMD="java"
    command -v java >/dev/null 2>&1 || {
        echo "ERROR: JAVA_HOME is not set and no 'java' command could be found in your PATH." >&2
        exit 1
    }
fi

if [ ! -f "$CLASSPATH" ] ; then
    echo "WARN: $CLASSPATH not found." >&2
    if command -v gradle >/dev/null 2>&1 ; then
        exec gradle "$@"
    else
        echo "ERROR: gradle-wrapper.jar is missing and 'gradle' is not installed." >&2
        echo "Open this project in Android Studio or run 'gradle wrapper --gradle-version 8.9' to generate it." >&2
        exit 1
    fi
fi

exec "$JAVACMD" $DEFAULT_JVM_OPTS $JAVA_OPTS $GRADLE_OPTS \
    "-Dorg.gradle.appname=gradlew" \
    -classpath "$CLASSPATH" \
    org.gradle.wrapper.GradleWrapperMain "$@"
