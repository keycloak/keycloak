package test.org.keycloak.quarkus.services.tracing;

import java.time.Duration;
import java.util.Map;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.propagation.TextMapGetter;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import org.junit.jupiter.api.Test;
import test.org.keycloak.quarkus.services.health.MetricsEnabledProfile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

@QuarkusTest
@TestProfile(MetricsEnabledProfile.class)
public class TraceStateDecoderTest {

    private static final TextMapGetter<Map<String, String>> GETTER = new TextMapGetter<>() {
        @Override
        public Iterable<String> keys(Map<String, String> carrier) {
            return carrier.keySet();
        }

        @Override
        public String get(Map<String, String> carrier, String key) {
            return carrier.get(key);
        }
    };

    @Test
    public void testValidTraceStateIsKept() {
        assertEquals(Map.of("a", "1", "b", "2"), extractTraceState("a=1 , b=2").asMap());
    }

    @Test
    public void testLongWhitespaceRunIsParsedInLinearTime() {
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> extractTraceState("a=1" + " ".repeat(100_000) + "x"));
    }

    private static TraceState extractTraceState(String traceState) {
        Map<String, String> headers = Map.of("traceparent", "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01", "tracestate", traceState);
        Context context = W3CTraceContextPropagator.getInstance().extract(Context.root(), headers, GETTER);
        return Span.fromContext(context).getSpanContext().getTraceState();
    }
}
