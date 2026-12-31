package uk.gov.defra.trade.imports.ins.backend.notification;

import io.awspring.cloud.sqs.annotation.SqsListener;
import io.awspring.cloud.sqs.listener.SqsHeaders;
import io.micrometer.core.annotation.Timed;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.MessageHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import uk.gov.defra.trade.imports.ins.backend.logging.ExceptionWithoutInput;
import uk.gov.defra.trade.imports.ins.backend.logging.LogFields;
import uk.gov.defra.trade.imports.ins.backend.logging.NamedValuesText;
import uk.gov.defra.trade.imports.ins.backend.logging.TraceContext;

@Slf4j
@Component
@RequiredArgsConstructor
public class NotificationSqsListener {

    public static final String CORRELATION_ID_ATTRIBUTE = "correlationId";

    private final JsonMapper jsonMapper;
    private final NotificationUpsertService upsertService;
    private final NotificationMessageMetrics messageMetrics;

    @SqsListener("${aws.sqs.notification.queue-url}")
    @Timed("listener.notification.time")
    public void receive(
            String body,
            @Header(name = SqsHeaders.MessageSystemAttributes.SQS_MESSAGE_GROUP_ID_HEADER, required = false) String aggregateId,
            @Header(name = SqsHeaders.MessageSystemAttributes.SQS_APPROXIMATE_RECEIVE_COUNT,
                required = false) String receiveCount,
            @Header(name = CORRELATION_ID_ATTRIBUTE, required = false) String correlationId,
            @Header(MessageHeaders.ID) UUID messageId) {

        TraceContext.runWithTraceId(
            traceIdOf(correlationId, messageId), () -> handle(body, aggregateId, receiveCount));
    }

    static String traceIdOf(String correlationId, UUID messageId) {
        return correlationId != null && !correlationId.isBlank() ? correlationId : messageId.toString();
    }

    private void handle(String body, String aggregateId, String receiveCount) {
        LogFields.withTenantMessage(
                NotificationLogFields.withNotification(log.atInfo(), aggregateId),
                NamedValuesText.of(
                    "receiveCount", receiveCount,
                    "bodyLength", body != null ? body.length() : 0))
            .log("Received notification event");

        if (aggregateId == null || aggregateId.isBlank()) {
            throw new SqsNonRetryableException("Missing or blank MESSAGE_GROUP_ID");
        }

        if (body == null || body.isBlank()) {
            throw new SqsNonRetryableException("Empty message body");
        }

        JsonNode parsedBody;
        try {
            parsedBody = jsonMapper.readTree(body);
        } catch (JacksonException e) {
            throw new SqsNonRetryableException(
                "Message body is not valid JSON", ExceptionWithoutInput.standingInFor(e));
        }

        String eventType = parsedBody.path("eventType").asString("");
        OutboxEventType resolved = OutboxEventType.fromWireValue(eventType)
            .orElseThrow(() -> new UnrecognisedEventTypeException(eventType));

        LogFields.withTenantMessage(
                NotificationLogFields.withNotification(log.atDebug(), aggregateId),
                NamedValuesText.of(NotificationLogFields.EVENT_TYPE, resolved))
            .log("Processing notification event");
        switch (upsertService.upsert(parsedBody)) {
            case STORED -> messageMetrics.recordProcessed();
            case SKIPPED_STALE -> messageMetrics.recordSkipped();
        }
    }
}
