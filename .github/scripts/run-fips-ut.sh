#!/usr/bin/env bash

JAVA_VERSION=25

dnf install -y "java-${JAVA_VERSION}-openjdk-devel"
# FIPS mode also needs the kernel FIPS flag, which the CI job sets with the .github/fake_fips module.
if ! update-crypto-policies --set FIPS || [ "$(cat /proc/sys/crypto/fips_enabled)" != "1" ]; then
  echo "FIPS mode is not enabled."
  exit 1
fi
export JAVA_HOME="/etc/alternatives/java_sdk_${JAVA_VERSION}"
# -Dcom.redhat.fips=true makes Environment.isJavaInFipsMode() skip the provider check, so the tests alone do not detect a JVM that is not in FIPS mode.
if ! "$JAVA_HOME/bin/java" -XshowSettings:security:providers -version > /tmp/java-security-providers.txt 2>&1 || ! grep -q -E "Provider name: SunPKCS11(-NSS)?-FIPS$" /tmp/java-security-providers.txt; then
  cat /tmp/java-security-providers.txt
  echo "Java is not in FIPS mode."
  exit 1
fi
# JDK 25.0.5+ offers the X25519MLKEM768 hybrid TLS group, which fails in FIPS mode when resolving from Maven Central
export MAVEN_OPTS="$MAVEN_OPTS -Djdk.tls.namedGroups=secp256r1,secp384r1,secp521r1,x25519,ffdhe2048,ffdhe3072"

# Build all dependent modules
./mvnw install -nsu -B -am -pl crypto/default,crypto/fips1402 -DskipTests

./mvnw test -nsu -B -pl crypto/default,crypto/fips1402 -Dcom.redhat.fips=true -Dredhat.crypto-policies=true
if [ $? -ne 0 ]; then
  exit 1
fi

./mvnw test -nsu -B -pl crypto/default,crypto/fips1402 -Dcom.redhat.fips=true -Dredhat.crypto-policies=true -Dorg.bouncycastle.fips.approved_only=true
