package org.keycloak.misc.vulns;

import java.util.Locale;

public enum Severity {

    CRITICAL, HIGH, MEDIUM, LOW, UNKNOWN;

    public static Severity of(String severity) {
        return Severity.valueOf(severity.toUpperCase(Locale.ROOT));
    }

    @Override
    public String toString() {
        return super.toString().toLowerCase();
    }

}
