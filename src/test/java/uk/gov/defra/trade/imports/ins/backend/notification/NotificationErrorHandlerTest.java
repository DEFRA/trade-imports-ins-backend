package uk.gov.defra.trade.imports.ins.backend.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static uk.gov.defra.trade.imports.ins.backend.logging.LogFields.EVENT_REFERENCE;
import static uk.gov.defra.trade.imports.ins.backend.logging.LogFields.TENANT_MESSAGE;
import static uk.gov.defra.trade.imports.ins.backend.logging.LogFields.TRACE_ID;
import static uk.gov.defra.trade.imports.ins.backend.notification.NotificationLogFields.EVENT_TYPE;
import static uk.gov.defra.trade.imports.ins.backend.notification.NotificationLogFields.SQS_MESSAGE_ID;
import static uk.gov.defra.trade.imports.ins.backend.testsupport.CapturedLogs.assertOneLineWithFieldsAndCause;
import static uk.gov.defra.trade.imports.ins.backend.testsupport.CapturedLogs.loggedBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import io.awspring.cloud.sqs.listener.SqsHeaders;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.GenericMessage;
import uk.gov.defra.trade.imports.ins.backend.testsupport.NotificationEventEnvelope;

class NotificationErrorHandlerTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final NotificationErrorHandler handler = new NotificationErrorHandler(new NotificationMessageMetrics(registry));

    @Test
    void handle_logsReferenceMessageIdAndThrowable_whenNonRetryable() {
        Message<Object> message = new GenericMessage<>("body",
            Map.of(SqsHeaders.MessageSystemAttributes.SQS_MESSAGE_GROUP_ID_HEADER,
                NotificationEventEnvelope.PREFIXED_AGGREGATE_ID));
        var ex = new SqsNonRetryableException("poison");

        List<ILoggingEvent> events = loggedBy(NotificationErrorHandler.class, () -> handler.handle(message, ex));

        assertOneLineWithFieldsAndCause(
            events,
            Level.ERROR,
            "Non-retryable error, message will be deleted",
            Map.of(
                EVENT_REFERENCE, NotificationEventEnvelope.DEFAULT_AGGREGATE_ID,
                TENANT_MESSAGE, SQS_MESSAGE_ID + " " + message.getHeaders().getId()),
            SqsNonRetryableException.class,
            "poison");
    }

    @Test
    void handle_logsTheRefusedEventTypeAndTheClassifiedCause_whenTheEventTypeIsUnrecognised() {
        Message<Object> message = new GenericMessage<>("body",
            Map.of(SqsHeaders.MessageSystemAttributes.SQS_MESSAGE_GROUP_ID_HEADER,
                NotificationEventEnvelope.PREFIXED_AGGREGATE_ID));
        var wrapped = new CompletionException(
            new UnrecognisedEventTypeException("uk.gov.defra.imports.notification.UnknownEvent"));

        List<ILoggingEvent> events = loggedBy(NotificationErrorHandler.class, () -> handler.handle(message, wrapped));

        assertOneLineWithFieldsAndCause(
            events,
            Level.ERROR,
            "Non-retryable error, message will be deleted",
            Map.of(
                EVENT_REFERENCE, NotificationEventEnvelope.DEFAULT_AGGREGATE_ID,
                TENANT_MESSAGE, SQS_MESSAGE_ID + " " + message.getHeaders().getId()
                    + ", " + EVENT_TYPE + " uk.gov.defra.imports.notification.UnknownEvent"),
            UnrecognisedEventTypeException.class,
            "Unrecognised eventType");
    }

    @Test
    void handle_logsReferenceMessageIdAndThrowable_whenRetryable() {
        Message<Object> message = new GenericMessage<>("body",
            Map.of(SqsHeaders.MessageSystemAttributes.SQS_MESSAGE_GROUP_ID_HEADER,
                NotificationEventEnvelope.PREFIXED_AGGREGATE_ID));
        var ex = new SqsRetryableException("transient");

        List<ILoggingEvent> events = loggedBy(NotificationErrorHandler.class,
            () -> catchThrowable(() -> handler.handle(message, ex)));

        assertOneLineWithFieldsAndCause(
            events,
            Level.WARN,
            "Retryable error, message left for retry",
            Map.of(
                EVENT_REFERENCE, NotificationEventEnvelope.DEFAULT_AGGREGATE_ID,
                TENANT_MESSAGE, SQS_MESSAGE_ID + " " + message.getHeaders().getId()),
            SqsRetryableException.class,
            "transient");
    }

    @Test
    void handle_logsTheClassifiedCause_whenTheRetryableExceptionIsWrapped() {
        Message<Object> message = new GenericMessage<>("body",
            Map.of(SqsHeaders.MessageSystemAttributes.SQS_MESSAGE_GROUP_ID_HEADER,
                NotificationEventEnvelope.PREFIXED_AGGREGATE_ID));
        var wrapped = new CompletionException(new SqsRetryableException("transient"));

        List<ILoggingEvent> events = loggedBy(NotificationErrorHandler.class,
            () -> catchThrowable(() -> handler.handle(message, wrapped)));

        assertOneLineWithFieldsAndCause(
            events,
            Level.WARN,
            "Retryable error, message left for retry",
            Map.of(
                EVENT_REFERENCE, NotificationEventEnvelope.DEFAULT_AGGREGATE_ID,
                TENANT_MESSAGE, SQS_MESSAGE_ID + " " + message.getHeaders().getId()),
            SqsRetryableException.class,
            "transient");
    }

    @Test
    void handle_logsTheOutcomeWithTheCorrelationIdAsTheTraceId() {
        Message<Object> message = new GenericMessage<>("body",
            Map.of(NotificationSqsListener.CORRELATION_ID_ATTRIBUTE, "correlation-1"));
        var ex = new SqsNonRetryableException("poison");

        List<ILoggingEvent> events = loggedBy(NotificationErrorHandler.class, () -> handler.handle(message, ex));

        assertThat(events).singleElement()
            .satisfies(event -> assertThat(event.getMDCPropertyMap()).containsEntry(TRACE_ID, "correlation-1"));
    }

    @Test
    void handle_logsTheOutcomeWithTheMessageIdAsTheTraceId_whenThereIsNoCorrelationId() {
        Message<Object> message = new GenericMessage<>("body");
        var ex = new SqsRetryableException("transient");

        List<ILoggingEvent> events = loggedBy(NotificationErrorHandler.class,
            () -> catchThrowable(() -> handler.handle(message, ex)));

        assertThat(events).singleElement()
            .satisfies(event -> assertThat(event.getMDCPropertyMap())
                .containsEntry(TRACE_ID, message.getHeaders().getId().toString()));
    }

    @Test
    void handle_rethrows_whenRetryable() {
        var ex = new SqsRetryableException("transient");

        assertThatThrownBy(() -> handler.handle(new GenericMessage<>("body"), ex))
            .isInstanceOf(SqsRetryableException.class);
    }

    @Test
    void handle_countsRetriedAndNotDiscarded_whenRetryable() {
        var ex = new SqsRetryableException("transient");

        catchThrowable(() -> handler.handle(new GenericMessage<>("body"), ex));

        assertThat(registry.counter("notification.ins.sqs.messages", "outcome", "retried").count()).isEqualTo(1);
        assertThat(registry.counter("notification.ins.sqs.messages", "outcome", "discarded").count()).isZero();
    }

    @Test
    void handle_returns_whenNonRetryable() {
        var ex = new SqsNonRetryableException("poison");

        assertThatNoException().isThrownBy(() -> handler.handle(new GenericMessage<>("body"), ex));
    }

    @Test
    void handle_countsDiscardedAndNotRetried_whenNonRetryable() {
        var ex = new SqsNonRetryableException("poison");

        handler.handle(new GenericMessage<>("body"), ex);

        assertThat(registry.counter("notification.ins.sqs.messages", "outcome", "discarded").count()).isEqualTo(1);
        assertThat(registry.counter("notification.ins.sqs.messages", "outcome", "retried").count()).isZero();
    }

    @Test
    void handle_walksNestedCause_toFindClassifiedCause() {
        var root = new SqsRetryableException("root");
        var wrapped = new RuntimeException("outer", new RuntimeException("middle", root));

        assertThatThrownBy(() -> handler.handle(new GenericMessage<>("body"), wrapped))
            .isInstanceOf(SqsRetryableException.class);
    }

    @Test
    void handle_countsRetried_whenClassifiedCauseIsNested() {
        var root = new SqsRetryableException("root");
        var wrapped = new RuntimeException("outer", new RuntimeException("middle", root));

        catchThrowable(() -> handler.handle(new GenericMessage<>("body"), wrapped));

        assertThat(registry.counter("notification.ins.sqs.messages", "outcome", "retried").count()).isEqualTo(1);
    }

    @Test
    void handle_treatsUnclassifiedAsNonRetryable() {
        var unknown = new IllegalStateException("unexpected");

        assertThatNoException().isThrownBy(() -> handler.handle(new GenericMessage<>("body"), unknown));
    }

    @Test
    void handle_countsDiscarded_whenUnclassified() {
        var unknown = new IllegalStateException("unexpected");

        handler.handle(new GenericMessage<>("body"), unknown);

        assertThat(registry.counter("notification.ins.sqs.messages", "outcome", "discarded").count()).isEqualTo(1);
    }
}
