#!/usr/bin/env bash

set -o pipefail

echo "Executing federation-sssd-setup.sh to prepare SSSD and PAM"
quarkus/dist/src/main/content/bin/federation-sssd-setup.sh

# Verbose SSSD logs to analyze intermittent "pam_authenticate failed : System error" (see #56026)
echo "Enabling SSSD debug logging"
for section in sssd nss pam; do
  if ! sed -n "/^\[$section\]/,/^\[/p" /etc/sssd/sssd.conf | grep -q '^debug_level'; then
    sed -i "/^\[$section\]/a debug_level = 6" /etc/sssd/sssd.conf
  fi
done
sed -i '/^\[domain\//a debug_level = 6' /etc/sssd/sssd.conf
systemctl restart sssd

if [[ "true" == "$1" ]]; then
  echo "Adding users and groups for the test"

  printf "%b" "password\n" | kinit admin
  ipa group-add --desc='test group' testgroup
  ipa user-add emily --first=Emily --last=Jones --email=Emily@jones.com --random
  ipa group-add-member testgroup --users=emily
  ipa user-add bart --first=bart --last=bart --email= --random
  ipa user-add david --first=david --last=david --random
  kdestroy

  ldapmodify -D "cn=Directory Manager" -w password <<EOF
dn: uid=emily,cn=users,cn=accounts,dc=example,dc=test
changetype: modify
replace: userpassword
userpassword: emily123

dn: uid=bart,cn=users,cn=accounts,dc=example,dc=test
changetype: modify
replace: userpassword
userpassword: bart123

dn: uid=david,cn=users,cn=accounts,dc=example,dc=test
changetype: modify
replace: userpassword
userpassword: david123

EOF

  printf "%b" "password\n" | kinit admin
  ipa user-disable david
  kdestroy
fi

echo "Installing jdk-21 in the container"
dnf install -y java-21-openjdk-devel
export JAVA_HOME=/etc/alternatives/java_sdk_21

echo "Building quarkus keyclok server with SSSD integration"
./mvnw install -nsu -B -e -pl testsuite/integration-arquillian/servers/auth-server/quarkus -Pauth-server-quarkus

echo "Executing SSSD tests"
./mvnw -f testsuite/integration-arquillian/tests/other/sssd/pom.xml test -Psssd-testing -Pauth-server-quarkus
result=$?

if [ $result -ne 0 ]; then
  echo "SSSD tests failed, dumping SSSD logs"
  for f in /var/log/sssd/*.log; do
    echo "::group::$f"
    tail -n 2000 "$f"
    echo "::endgroup::"
  done
fi

exit $result
