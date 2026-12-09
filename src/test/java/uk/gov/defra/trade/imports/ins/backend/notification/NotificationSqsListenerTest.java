package uk.gov.defra.trade.imports.ins.backend.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.assertj.core.api.Assertions.entry;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static uk.gov.defra.trade.imports.ins.backend.testsupport.CapturedLogs.assertOneLine;
import static uk.gov.defra.trade.imports.ins.backend.testsupport.CapturedLogs.keyValues;
import static uk.gov.defra.trade.imports.ins.backend.testsupport.CapturedLogs.loggedBy;
import static uk.gov.defra.trade.imports.ins.backend.testsupport.CapturedLogs.loggedLinesOf;
import static uk.gov.defra.trade.imports.ins.backend.testsupport.NotificationEventEnvelope.DEFAULT_AGGREGATE_ID;
import static uk.gov.defra.trade.imports.ins.backend.testsupport.NotificationEventEnvelope.DEFAULT_ORGANISATION_ID;
import static uk.gov.defra.trade.imports.ins.backend.testsupport.UpsertedDocuments.lastUpsertUpdateDocument;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import uk.gov.defra.trade.imports.ins.backend.logging.ExceptionWithoutInput;
import uk.gov.defra.trade.imports.ins.backend.testsupport.CapturedLogs.LoggedLine;
import uk.gov.defra.trade.imports.ins.backend.testsupport.NotificationEventEnvelope;

@ExtendWith(MockitoExtension.class)
class NotificationSqsListenerTest {

    private static final UUID MESSAGE_ID = UUID.randomUUID();

    @Mock
    private MongoTemplate mongoTemplate;

    private SimpleMeterRegistry registry;
    private NotificationSqsListener listener;

    @BeforeEach
    void setup() {
        registry = new SimpleMeterRegistry();
        listener = new NotificationSqsListener(
            new ObjectMapper(), new NotificationUpsertService(mongoTemplate), new NotificationMessageMetrics(registry));
    }

    @Test
    void receive_storesTheNotification_forKnownEventType() {
        listener.receive(notificationEdited(), DEFAULT_AGGREGATE_ID, "1", null, MESSAGE_ID);

        assertStoredVersionOneOfTheAggregate();
    }

    @Test
    void receive_countsTheMessageProcessed_whenTheNotificationIsStored() {
        listener.receive(notificationEdited(), DEFAULT_AGGREGATE_ID, "1", null, MESSAGE_ID);

        assertThat(processedCount()).isEqualTo(1);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("refusedMessages")
    void receive_throwsNonRetryableWithFixedText_storesNothing_andLeavesTheProcessedCountAtZero_whenTheMessageIsRefused(
            String refusal, String body, String aggregateId, String expectedMessage) {
        assertThatThrownBy(() -> listener.receive(body, aggregateId, "1", null, MESSAGE_ID))
            .isInstanceOf(SqsNonRetryableException.class)
            .hasMessage(expectedMessage);

        verifyNoInteractions(mongoTemplate);
        assertThat(processedCount()).isZero();
    }

    private static Stream<Arguments> refusedMessages() {
        return Stream.of(
            Arguments.of("blank body", "", DEFAULT_AGGREGATE_ID, "Empty message body"),
            Arguments.of("null body", null, DEFAULT_AGGREGATE_ID, "Empty message body"),
            Arguments.of("invalid JSON", "not json {{", DEFAULT_AGGREGATE_ID, "Message body is not valid JSON"),
            Arguments.of("unrecognised event type", eventBody("UnknownEvent"), DEFAULT_AGGREGATE_ID, "Unrecognised eventType"),
            Arguments.of("blank aggregate id", notificationEdited(), "", "Missing or blank MESSAGE_GROUP_ID"),
            Arguments.of("null aggregate id", notificationEdited(), null, "Missing or blank MESSAGE_GROUP_ID"));
    }

    @Test
    void receive_logsTheUnrecognisedEventType_whenTheEventTypeIsUnknown() {
        AtomicReference<SqsNonRetryableException> refused = new AtomicReference<>();
        List<ILoggingEvent> lines = loggedBy(NotificationSqsListener.class, Level.WARN, () -> {
            try {
                listener.receive(eventBody("UnknownEvent"), DEFAULT_AGGREGATE_ID, "1", null, MESSAGE_ID);
            } catch (SqsNonRetryableException expected) {
                refused.set(expected);
            }
        });

        assertThat(refused.get()).isNotNull().hasMessage("Unrecognised eventType");
        ILoggingEvent line = assertOneLine(lines, Level.WARN, "Refused message with an unrecognised eventType");
        assertThat(keyValues(line))
            .containsOnly(
                entry("event.reference", DEFAULT_AGGREGATE_ID),
                entry("tenant.message", "eventType uk.gov.defra.imports.notification.UnknownEvent"));
    }

    @Test
    void receive_usesTheStandInCauseWithoutTheBody_whenTheBodyIsNotValidJson() {
        SqsNonRetryableException thrown = catchThrowableOfType(SqsNonRetryableException.class,
            () -> listener.receive("Alice Example, 1 High Street", DEFAULT_AGGREGATE_ID, "1", null, MESSAGE_ID));

        assertThat(thrown.getMessage()).isEqualTo("Message body is not valid JSON");
        assertThat(thrown.getCause())
            .isInstanceOf(ExceptionWithoutInput.class)
            .hasMessage("Exception whose message can quote its input: com.fasterxml.jackson.core.JsonParseException")
            .hasNoCause();
        assertThat(thrown.getCause().getMessage()).doesNotContain("Alice").doesNotContain("High Street");
    }

    @Test
    void receive_countsTheMessageAsSkipped_notProcessed_whenTheUpsertSkipsAStaleEvent() {
        when(mongoTemplate.upsert(any(Query.class), any(Update.class), eq(AggregatedNotification.class)))
            .thenThrow(new DuplicateKeyException("E11000 duplicate key error collection: notifications"));

        listener.receive(notificationEdited(), DEFAULT_AGGREGATE_ID, "1", null, MESSAGE_ID);

        assertThat(registry.counter("notification.ins.sqs.messages", "outcome", "skipped").count()).isEqualTo(1);
        assertThat(registry.counter("notification.ins.sqs.messages", "outcome", "processed").count()).isZero();
    }

    @Test
    void receive_logsTheBareReferenceAndTheMessageMetadata_whenTheAggregateIdCarriesTheRoutingPrefix() {
        String prefixedAggregateId = "Imports.Notification.GBN-AG.GBN-AG-26-000001";
        String body = notificationEdited();

        List<ILoggingEvent> lines = loggedBy(NotificationSqsListener.class, Level.DEBUG,
            () -> listener.receive(body, prefixedAggregateId, "2", null, MESSAGE_ID));

        List<LoggedLine> logged = loggedLinesOf(lines);
        assertThat(logged).hasSize(2);
        assertThat(logged.get(0)).isEqualTo(new LoggedLine(
            "Received notification event",
            "GBN-AG-26-000001",
            "receiveCount 2, bodyLength " + body.length()));
        assertThat(logged.get(1).message()).isEqualTo("Processing notification event");
        assertThat(logged.get(1).reference()).isEqualTo("GBN-AG-26-000001");
        assertThat(logged.get(1).tenantMessage()).isEqualTo("eventType NOTIFICATION_EDITED");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "NotificationCreated",
        "NotificationAmendmentRequested",
        "NotificationAmendmentCancelled",
        "NotificationDeleted",
        "NotificationSubmissionDeleted"
    })
    void receive_storesTheNotification_forEachLifecycleEventType(String eventName) {
        listener.receive(eventBody(eventName), DEFAULT_AGGREGATE_ID, "1", null, MESSAGE_ID);

        assertStoredVersionOneOfTheAggregate();
    }

    private double processedCount() {
        return registry.counter("notification.ins.sqs.messages", "outcome", "processed").count();
    }

    private void assertStoredVersionOneOfTheAggregate() {
        Document stored = lastUpsertUpdateDocument(mongoTemplate);
        assertThat(stored.get("$setOnInsert", Document.class)).containsEntry("_id", DEFAULT_AGGREGATE_ID);
        assertThat(stored.get("$set", Document.class))
            .containsEntry("aggregateVersion", 1L)
            .containsEntry("organisationId", DEFAULT_ORGANISATION_ID);
    }

    private static String notificationEdited() {
        return eventBody("NotificationEdited");
    }

    private static String eventBody(String eventName) {
        return NotificationEventEnvelope.headerOnly(
            DEFAULT_AGGREGATE_ID, 1, DEFAULT_ORGANISATION_ID, "uk.gov.defra.imports.notification." + eventName);
    }
}
