package my.project.observability;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;

/**
 * Attaches an {@link OpenTelemetryAppender} to the Logback root logger when the application context starts and
 * detaches it when the context closes.
 * <p>
 * The appender is added in code rather than in {@code logback-spring.xml}: a custom Logback file would replace
 * Spring Boot's own console setup, including the structured (JSON) format chosen with
 * {@code logging.structured.format.console}. The trade-off is that the few log lines written before the context
 * starts (banner, Config Server import) reach only the console, not the OTLP backend.
 * <p>
 * The appender takes the trace context from the current OpenTelemetry {@code Context} (Micrometer Tracing uses the
 * OpenTelemetry bridge), so the records carry the trace and span ids without copying the MDC.
 */
class OpenTelemetryLogbackAppenderInstaller implements InitializingBean, DisposableBean {

    static final String APPENDER_NAME = "OTEL";

    private final OpenTelemetry openTelemetry;

    OpenTelemetryLogbackAppenderInstaller(OpenTelemetry openTelemetry) {
        this.openTelemetry = openTelemetry;
    }

    @Override
    public void afterPropertiesSet() {
        if (!(LoggerFactory.getILoggerFactory() instanceof LoggerContext context)) {
            return;
        }
        Logger root = context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        if (root.getAppender(APPENDER_NAME) == null) {
            OpenTelemetryAppender appender = new OpenTelemetryAppender();
            appender.setName(APPENDER_NAME);
            appender.setContext(context);
            // logger name, thread and exception details as attributes of the log record
            appender.setCaptureExperimentalAttributes(true);
            appender.start();
            root.addAppender(appender);
        }
        // connects every OpenTelemetryAppender of the Logback context to the SDK built by Spring Boot
        OpenTelemetryAppender.install(openTelemetry);
    }

    @Override
    public void destroy() {
        if (LoggerFactory.getILoggerFactory() instanceof LoggerContext context) {
            Logger root = context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
            var appender = root.getAppender(APPENDER_NAME);
            if (appender != null) {
                root.detachAppender(appender);
                appender.stop();
            }
        }
    }
}
