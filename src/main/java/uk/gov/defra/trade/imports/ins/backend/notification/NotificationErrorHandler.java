package uk.gov.defra.trade.imports.ins.backend.notification;

import static uk.gov.defra.trade.imports.ins.backend.notification.NotificationLogFields.EVENT_TYPE;
import static uk.gov.defra.trade.imports.ins.backend.notification.NotificationLogFields.SQS_MESSAGE_ID;

import io.awspring.cloud.sqs.listener.SqsHeaders;
import io.awspring.cloud.sqs.listener.errorhandler.ErrorHandler;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageHeaders;
import org.springframework.stereotype.Component;
import uk.gov.defra.trade.imports.ins.backend.logging.LogFields;
import uk.gov.defra.trade.imports.ins.backend.logging.NamedValuesText;
import uk.gov.defra.trade.imports.ins.backend.logging.TraceContext;

@Slf4j
@Component
@RequiredArgsConstructor
public class NotificationErrorHandler implements ErrorHandler<Object> {

    private final NotificationMessageMetrics messageMetrics;

    @Override
    public void handle(Message<Object> message, Throwable t) {
        MessageHeaders headers = message.getHeaders();
        String correlationId = headers.get(NotificationSqsListener.CORRELATION_ID_ATTRIBUTE, String.class);
        TraceContext.runWithTraceId(
            NotificationSqsListener.traceIdOf(correlationId, headers.getId()), () -> retryOrDiscard(headers, t));
    }

    private void retryOrDiscard(MessageHeaders headers, Throwable t) {
        Optional<SqsRetryableException> retryable = classifiedCause(t)
            .filter(SqsRetryableException.class::isInstance)
            .map(SqsRetryableException.class::cast);
        Object aggregateId = headers.get(SqsHeaders.MessageSystemAttributes.SQS_MESSAGE_GROUP_ID_HEADER);
        UUID messageId = headers.getId();
        if (retryable.isPresent()) {
            messageMetrics.recordRetried();
            LogFields.withTenantMessage(
                    NotificationLogFields.withNotification(
                        log.atWarn(), Objects.toString(aggregateId, null)),
                    NamedValuesText.of(SQS_MESSAGE_ID, messageId))
                .setCause(classifiedCause(t).orElse(t))
                .log("Retryable error, message left for retry");
            throw retryable.get();
        }

        messageMetrics.recordDiscarded();
        LogFields.withTenantMessage(
                NotificationLogFields.withNotification(
                    log.atError(), Objects.toString(aggregateId, null)),
                NamedValuesText.of(SQS_MESSAGE_ID, messageId, EVENT_TYPE, refusedEventType(t)))
            .setCause(classifiedCause(t).orElse(t))
            .log("Non-retryable error, message will be deleted");
    }

    private String refusedEventType(Throwable t) {
        return classifiedCause(t)
            .filter(UnrecognisedEventTypeException.class::isInstance)
            .map(UnrecognisedEventTypeException.class::cast)
            .map(UnrecognisedEventTypeException::getEventType)
            .orElse(null);
    }

    private Optional<Throwable> classifiedCause(Throwable t) {
        return Stream.iterate(t, Objects::nonNull, Throwable::getCause)
            .filter(cause -> cause instanceof SqsRetryableException || cause instanceof SqsNonRetryableException)
            .findFirst();
    }
}
