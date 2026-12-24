package my.project.observability;

import ch.qos.logback.classic.LoggerContext;
import io.micrometer.observation.ObservationPredicate;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.OpenTelemetryTracingAutoConfiguration;
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.SdkTracerProviderBuilderCustomizer;
import org.springframework.boot.opentelemetry.autoconfigure.OpenTelemetrySdkAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * Shared observability setup of the nanoMarket services, on top of what Spring Boot configures by itself
 * (OTLP export of traces, metrics and logs; the endpoint is set in the Config Server configuration):
 * <ul>
 *     <li>Logback is bridged to OpenTelemetry, so log records reach the backend with the trace and span ids
 *     (see {@link OpenTelemetryLogbackAppenderInstaller});</li>
 *     <li>a trace starts only with an incoming request or message (see {@link IncomingRequestSampler});</li>
 *     <li>infrastructure requests are not observed, neither traced nor counted in the HTTP server metrics:
 *     {@code /actuator/**} (the compose healthchecks every few seconds) and {@code /eureka/**} (registry fetches,
 *     heartbeats and replication handled by the Eureka server).</li>
 * </ul>
 */
@AutoConfiguration(after = { OpenTelemetrySdkAutoConfiguration.class, OpenTelemetryTracingAutoConfiguration.class })
public class ObservabilityAutoConfiguration {

    /** Path prefixes of the infrastructure requests that are not observed. */
    static final List<String> IGNORED_PATHS = List.of("/actuator", "/eureka/");

    static boolean isIgnored(String path) {
        return IGNORED_PATHS.stream().anyMatch(path::startsWith);
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({ OpenTelemetryAppender.class, LoggerContext.class })
    @ConditionalOnBean(OpenTelemetry.class)
    static class LogbackAppenderConfiguration {

        @Bean
        OpenTelemetryLogbackAppenderInstaller openTelemetryLogbackAppenderInstaller(OpenTelemetry openTelemetry) {
            return new OpenTelemetryLogbackAppenderInstaller(openTelemetry);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBean(Sampler.class)
    static class SamplerConfiguration {

        /** Wraps the sampler Spring Boot builds from management.tracing.sampling.* and keeps its settings. */
        @Bean
        SdkTracerProviderBuilderCustomizer incomingRequestSamplerCustomizer(Sampler sampler) {
            return builder -> builder.setSampler(new IncomingRequestSampler(sampler));
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    static class ServletInfrastructureRequestsConfiguration {

        @Bean
        ObservationPredicate noInfrastructureServerObservations() {
            return (name, context) -> !(context instanceof
                    org.springframework.http.server.observation.ServerRequestObservationContext request
                    && isIgnored(request.getCarrier().getRequestURI()));
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.REACTIVE)
    static class ReactiveInfrastructureRequestsConfiguration {

        @Bean
        ObservationPredicate noInfrastructureServerObservations() {
            return (name, context) -> !(context instanceof
                    org.springframework.http.server.reactive.observation.ServerRequestObservationContext request
                    && isIgnored(request.getCarrier().getPath().pathWithinApplication().value()));
        }
    }
}
