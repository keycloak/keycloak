/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.keycloak.quarkus.runtime.tracing;

import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.api.trace.TraceStateBuilder;

import static io.opentelemetry.api.internal.Utils.checkArgument;

/**
 * Copy of {@code W3CTraceContextEncoding#decodeTraceState} from OpenTelemetry 1.67.0. Earlier versions of that method take
 * quadratic time on long whitespace runs (CVE-2026-118259).
 */
public final class TraceStateDecoder {

    private static final int TRACESTATE_MAX_MEMBERS = 32;
    private static final char TRACESTATE_KEY_VALUE_DELIMITER = '=';
    private static final char TRACESTATE_ENTRY_DELIMITER = ',';

    private TraceStateDecoder() {
    }

    public static TraceState decodeTraceState(String traceStateHeader) {
        TraceStateBuilder traceStateBuilder = TraceState.builder();
        int memberCount = 0;
        int end = traceStateHeader.length();
        // Scan backwards because the builder prepends entries. Use literal comma searches to avoid
        // backtracking.
        while (end > 0) {
            int start = traceStateHeader.lastIndexOf(TRACESTATE_ENTRY_DELIMITER, end - 1) + 1;
            int nextEnd = start - 1;
            while (start < end && isOptionalWhitespace(traceStateHeader.charAt(start))) {
                start++;
            }
            while (end > start && isOptionalWhitespace(traceStateHeader.charAt(end - 1))) {
                end--;
            }
            if (start < end) {
                memberCount++;
                checkArgument(memberCount <= TRACESTATE_MAX_MEMBERS, "TraceState has too many elements.");
                int index = traceStateHeader.indexOf(TRACESTATE_KEY_VALUE_DELIMITER, start);
                checkArgument(index != -1 && index < end, "Invalid TraceState list-member format.");
                traceStateBuilder.put(
                        traceStateHeader.substring(start, index), traceStateHeader.substring(index + 1, end));
            }
            end = nextEnd;
        }
        TraceState traceState = traceStateBuilder.build();
        if (traceState.size() != memberCount) {
            // Validation failure, drop the tracestate
            return TraceState.getDefault();
        }
        return traceState;
    }

    private static boolean isOptionalWhitespace(char character) {
        return character == ' ' || character == '\t';
    }
}
