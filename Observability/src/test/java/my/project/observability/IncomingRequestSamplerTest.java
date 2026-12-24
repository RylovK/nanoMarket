package my.project.observability;

import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import io.opentelemetry.sdk.trace.samplers.SamplingDecision;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class IncomingRequestSamplerTest {

    private static final String TRACE_ID = "0af7651916cd43dd8448eb211c80319c";

    private final Sampler sampler = new IncomingRequestSampler(Sampler.parentBased(Sampler.alwaysOn()));

    @ParameterizedTest
    @EnumSource(value = SpanKind.class, names = { "SERVER", "CONSUMER" })
    void startsTraceForIncomingRequestOrMessage(SpanKind kind) {
        assertThat(decision(Context.root(), kind)).isEqualTo(SamplingDecision.RECORD_AND_SAMPLE);
    }

    @ParameterizedTest
    @EnumSource(value = SpanKind.class, names = { "CLIENT", "PRODUCER", "INTERNAL" })
    void dropsBackgroundWorkWithoutParent(SpanKind kind) {
        assertThat(decision(Context.root(), kind)).isEqualTo(SamplingDecision.DROP);
    }

    @ParameterizedTest
    @EnumSource(value = SpanKind.class, names = { "CLIENT", "PRODUCER", "INTERNAL" })
    void keepsChildSpansOfSampledTrace(SpanKind kind) {
        assertThat(decision(parent(TraceFlags.getSampled()), kind)).isEqualTo(SamplingDecision.RECORD_AND_SAMPLE);
    }

    @ParameterizedTest
    @EnumSource(value = SpanKind.class, names = { "SERVER", "CLIENT" })
    void followsParentThatWasNotSampled(SpanKind kind) {
        assertThat(decision(parent(TraceFlags.getDefault()), kind)).isEqualTo(SamplingDecision.DROP);
    }

    private SamplingDecision decision(Context parent, SpanKind kind) {
        return sampler.shouldSample(parent, TRACE_ID, "span", kind, Attributes.empty(), List.of()).getDecision();
    }

    private static Context parent(TraceFlags flags) {
        SpanContext spanContext = SpanContext.createFromRemoteParent(TRACE_ID, "b7ad6b7169203331", flags,
                TraceState.getDefault());
        return Context.root().with(Span.wrap(spanContext));
    }
}
