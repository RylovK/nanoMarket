package my.project.observability;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import io.micrometer.observation.ObservationPredicate;
import io.micrometer.registry.otlp.ExemplarContextProvider;
import io.micrometer.registry.otlp.OtlpMeterRegistry;
import io.micrometer.registry.otlp.OtlpMetricsSender;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.micrometer.metrics.autoconfigure.MetricsAutoConfiguration;
import org.springframework.boot.micrometer.metrics.autoconfigure.export.otlp.OtlpMetricsExportAutoConfiguration;
import org.springframework.boot.micrometer.tracing.autoconfigure.MicrometerTracingAutoConfiguration;
import org.springframework.boot.micrometer.tracing.autoconfigure.otlp.OtlpExemplarsAutoConfiguration;
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.OpenTelemetryTracingAutoConfiguration;
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.SdkTracerProviderBuilderCustomizer;
import org.springframework.boot.opentelemetry.autoconfigure.OpenTelemetrySdkAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.http.server.reactive.MockServerHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ObservabilityAutoConfigurationTest {

    private static final AutoConfigurations AUTO_CONFIGURATION =
            AutoConfigurations.of(ObservabilityAutoConfiguration.class);

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AUTO_CONFIGURATION);

    private final Logger root = ((LoggerContext) LoggerFactory.getILoggerFactory())
            .getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);

    @AfterEach
    void detachAppender() {
        var appender = root.getAppender(OpenTelemetryLogbackAppenderInstaller.APPENDER_NAME);
        if (appender != null) {
            root.detachAppender(appender);
        }
    }

    @Test
    void attachesTheAppenderWhileTheContextIsRunning() {
        contextRunner
                .withBean(OpenTelemetry.class, OpenTelemetry::noop)
                .run(context -> {
                    assertThat(context).hasSingleBean(OpenTelemetryLogbackAppenderInstaller.class);
                    assertThat(root.getAppender(OpenTelemetryLogbackAppenderInstaller.APPENDER_NAME))
                            .isInstanceOf(OpenTelemetryAppender.class)
                            .matches(appender -> appender.isStarted());
                });

        // detached when the context closes
        assertThat(root.getAppender(OpenTelemetryLogbackAppenderInstaller.APPENDER_NAME)).isNull();
    }

    @Test
    void attachesTheAppenderOnlyOnce() {
        contextRunner
                .withBean(OpenTelemetry.class, OpenTelemetry::noop)
                .run(context -> {
                    new OpenTelemetryLogbackAppenderInstaller(OpenTelemetry.noop()).afterPropertiesSet();

                    var appenders = new java.util.ArrayList<>();
                    root.iteratorForAppenders().forEachRemaining(appenders::add);
                    assertThat(appenders)
                            .filteredOn(OpenTelemetryAppender.class::isInstance)
                            .hasSize(1);
                });
    }

    @Test
    void backsOffWithoutOpenTelemetry() {
        contextRunner.run(context -> {
            assertThat(context).doesNotHaveBean(OpenTelemetryLogbackAppenderInstaller.class);
            assertThat(context).doesNotHaveBean(SdkTracerProviderBuilderCustomizer.class);
            assertThat(root.getAppender(OpenTelemetryLogbackAppenderInstaller.APPENDER_NAME)).isNull();
        });
    }

    @Test
    void wrapsTheSamplerOfSpringBoot() {
        contextRunner
                .withBean(Sampler.class, Sampler::alwaysOn)
                .run(context -> assertThat(context).hasSingleBean(SdkTracerProviderBuilderCustomizer.class));
    }

    @Test
    void linksOtlpMetricsToTheActiveSpanWithExemplars() {
        contextRunner
                .withConfiguration(AutoConfigurations.of(
                        OpenTelemetrySdkAutoConfiguration.class,
                        OpenTelemetryTracingAutoConfiguration.class,
                        MicrometerTracingAutoConfiguration.class,
                        OtlpExemplarsAutoConfiguration.class,
                        MetricsAutoConfiguration.class,
                        OtlpMetricsExportAutoConfiguration.class))
                // the registry also publishes when the context closes: nothing must reach the network
                .withBean(OtlpMetricsSender.class, () -> _ -> { })
                .withPropertyValues(
                        "management.opentelemetry.otlp.endpoint=http://localhost:4318",
                        "management.otlp.metrics.export.step=10m",
                        "management.tracing.sampling.probability=1.0")
                .run(context -> {
                    assertThat(context).hasSingleBean(OtlpMeterRegistry.class);
                    assertThat(context).hasSingleBean(ExemplarContextProvider.class);
                    var exemplars = context.getBean(ExemplarContextProvider.class);
                    var tracer = context.getBean(Tracer.class);

                    assertThat(exemplars.getExemplarContext()).isNull();

                    // an incoming request: IncomingRequestSampler drops root spans of any other kind
                    var span = tracer.spanBuilder().name("http post /api/v1/orders").kind(Span.Kind.SERVER).start();
                    try (var ignored = tracer.withSpan(span)) {
                        assertThat(span.context().sampled()).isTrue();
                        assertThat(span.context().traceId()).matches("[0-9a-f]{32}");
                        assertThat(span.context().spanId()).matches("[0-9a-f]{16}");

                        var exemplar = exemplars.getExemplarContext();
                        assertThat(exemplar).isNotNull();
                        assertThat(exemplar.getTraceId()).isEqualTo(span.context().traceId());
                        assertThat(exemplar.getSpanId()).isEqualTo(span.context().spanId());
                    } finally {
                        span.end();
                    }

                    assertThat(exemplars.getExemplarContext()).isNull();
                });
    }

    @Test
    void skipsInfrastructureRequestsInServletApplication() {
        new WebApplicationContextRunner()
                .withConfiguration(AUTO_CONFIGURATION)
                .run(context -> {
                    ObservationPredicate predicate = context.getBean(ObservationPredicate.class);

                    assertThat(predicate.test("http.server.requests", servletRequest("/actuator/health/readiness")))
                            .isFalse();
                    assertThat(predicate.test("http.server.requests", servletRequest("/eureka/apps/delta")))
                            .isFalse();
                    assertThat(predicate.test("http.server.requests", servletRequest("/api/v1/orders"))).isTrue();
                });
    }

    @Test
    void skipsInfrastructureRequestsInReactiveApplication() {
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(AUTO_CONFIGURATION)
                .run(context -> {
                    ObservationPredicate predicate = context.getBean(ObservationPredicate.class);

                    assertThat(predicate.test("http.server.requests", reactiveRequest("/actuator/health/readiness")))
                            .isFalse();
                    assertThat(predicate.test("http.server.requests", reactiveRequest("/api/v1/orders"))).isTrue();
                });
    }

    private static ServerRequestObservationContext servletRequest(String uri) {
        return new ServerRequestObservationContext(new MockHttpServletRequest("GET", uri),
                new MockHttpServletResponse());
    }

    private static org.springframework.http.server.reactive.observation.ServerRequestObservationContext reactiveRequest(
            String uri) {
        return new org.springframework.http.server.reactive.observation.ServerRequestObservationContext(
                MockServerHttpRequest.get(uri).build(), new MockServerHttpResponse(), Map.of());
    }
}
