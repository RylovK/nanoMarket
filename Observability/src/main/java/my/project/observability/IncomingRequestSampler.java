package my.project.observability;

import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.data.LinkData;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import io.opentelemetry.sdk.trace.samplers.SamplingResult;

import java.util.List;

/**
 * Starts a trace only for an incoming request ({@link SpanKind#SERVER}) or an incoming message
 * ({@link SpanKind#CONSUMER}); every other decision is left to the delegate (Spring Boot's sampler, which follows
 * the parent and the configured probability).
 * <p>
 * Without it, background work produces a stream of one-span traces: the Eureka client fetching the registry every
 * few seconds and sending heartbeats, connection pool and Redis calls outside of any request. They are not part of
 * a user operation and only hide the useful traces. Spans with a parent are not affected, so a database query made
 * while serving a request stays in that request's trace.
 */
class IncomingRequestSampler implements Sampler {

    private final Sampler delegate;

    IncomingRequestSampler(Sampler delegate) {
        this.delegate = delegate;
    }

    @Override
    public SamplingResult shouldSample(Context parentContext, String traceId, String name, SpanKind spanKind,
                                       Attributes attributes, List<LinkData> parentLinks) {
        boolean root = !Span.fromContext(parentContext).getSpanContext().isValid();
        if (root && spanKind != SpanKind.SERVER && spanKind != SpanKind.CONSUMER) {
            return SamplingResult.drop();
        }
        return delegate.shouldSample(parentContext, traceId, name, spanKind, attributes, parentLinks);
    }

    @Override
    public String getDescription() {
        return "IncomingRequestSampler{" + delegate.getDescription() + "}";
    }
}
