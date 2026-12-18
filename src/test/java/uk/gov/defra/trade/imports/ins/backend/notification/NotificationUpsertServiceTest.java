package uk.gov.defra.trade.imports.ins.backend.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static uk.gov.defra.trade.imports.ins.backend.testsupport.CapturedLogs.loggedBy;
import static uk.gov.defra.trade.imports.ins.backend.testsupport.CapturedLogs.loggedLinesOf;
import static uk.gov.defra.trade.imports.ins.backend.testsupport.JvmDefaultZoneExtension.EAST_OF_UTC;
import static uk.gov.defra.trade.imports.ins.backend.testsupport.JvmDefaultZoneExtension.WEST_OF_UTC;
import static uk.gov.defra.trade.imports.ins.backend.testsupport.UpsertedDocuments.lastUpsertUpdateDocument;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import uk.gov.defra.trade.imports.ins.backend.testsupport.CapturedLogs.LoggedLine;
import uk.gov.defra.trade.imports.ins.backend.testsupport.JvmDefaultZoneExtension;
import uk.gov.defra.trade.imports.ins.backend.testsupport.NotificationEventEnvelope;

@ExtendWith(MockitoExtension.class)
class NotificationUpsertServiceTest {

    private static final String ORGANISATION_ID = "5900001";

    @Mock
    private MongoTemplate mongoTemplate;

    private NotificationUpsertService service;
    private final ObjectMapper mapper = new ObjectMapper();

    @RegisterExtension
    final JvmDefaultZoneExtension jvmDefaultZone = new JvmDefaultZoneExtension();

    @BeforeEach
    void setup() {
        service = new NotificationUpsertService(mongoTemplate);
    }

    @Test
    void upsert_shouldUpsertTheSnapshot_onlyOverAnOlderStoredVersion() throws Exception {
        JsonNode body = mapper.readTree(fullNotificationEdited(3));

        service.upsert(body);

        ArgumentCaptor<Query> queryCaptor = ArgumentCaptor.forClass(Query.class);
        verify(mongoTemplate).upsert(queryCaptor.capture(), any(Update.class), eq(AggregatedNotification.class));

        Document queryDoc = queryCaptor.getValue().getQueryObject();
        assertThat(queryDoc).containsEntry("_id", "agg-1");
        Document versionFilter = queryDoc.get("aggregateVersion", Document.class);
        assertThat(versionFilter).containsEntry("$lt", 3L);

        Document updateDoc = lastUpsertUpdateDocument(mongoTemplate);
        Document setOnInsert = updateDoc.get("$setOnInsert", Document.class);
        assertThat(setOnInsert).containsEntry("_id", "agg-1");
        Document setFields = updateDoc.get("$set", Document.class);
        assertThat(setFields).containsEntry("referenceNumber", "GBN-AG-26-001")
            .containsEntry("status", "DRAFT")
            .containsEntry("originCountry", "GB")
            .containsEntry("organisationId", ORGANISATION_ID);
    }

    @Test
    void upsert_shouldRejectAsNonRetryable_whenAggregateIdIsMissing() throws Exception {
        JsonNode body = mapper.readTree("""
            {"aggregateVersion":1,"eventType":"uk.gov.defra.imports.notification.NotificationEdited"}
            """);
        assertThatThrownBy(() -> service.upsert(body))
            .isInstanceOf(SqsNonRetryableException.class)
            .hasMessageContaining("aggregateId");
    }

    @Test
    void upsert_shouldRejectAsNonRetryable_whenAggregateVersionIsMissing() throws Exception {
        JsonNode body = mapper.readTree("""
            {"aggregateId":"agg-1","eventType":"uk.gov.defra.imports.notification.NotificationEdited"}
            """);
        assertThatThrownBy(() -> service.upsert(body))
            .isInstanceOf(SqsNonRetryableException.class)
            .hasMessageContaining("aggregateVersion");
    }

    @Test
    void upsert_shouldRejectAsNonRetryable_whenOrganisationIdIsMissing() throws Exception {
        JsonNode body = mapper.readTree("""
            {"aggregateId":"agg-1","aggregateVersion":1}
            """);
        assertThatThrownBy(() -> service.upsert(body))
            .isInstanceOf(SqsNonRetryableException.class)
            .hasMessageContaining("organisationId")
            .hasMessageContaining("agg-1");
    }

    @Test
    void upsert_shouldRejectAsNonRetryable_whenIssueDateTimeIsNotADate() throws Exception {
        JsonNode body = mapper.readTree(NotificationEventEnvelope.withData(
            NotificationEventEnvelope.DEFAULT_AGGREGATE_ID,
            1,
            ORGANISATION_ID,
            NotificationEventEnvelope.NOTIFICATION_EDITED,
            """
            {
              "exchangedDocument": {
                "issueDateTime": "not-a-date"
              }
            }
            """));

        assertThatThrownBy(() -> service.upsert(body))
            .isInstanceOf(SqsNonRetryableException.class)
            .hasMessageContaining("issueDateTime")
            .hasMessageContaining("agg-1");
    }

    @ParameterizedTest
    @ValueSource(strings = {WEST_OF_UTC, EAST_OF_UTC})
    void upsert_shouldSetTheUtcCalendarDayOfTheScheduledArrival_whateverTheJvmDefaultZone(
        String zoneId) throws Exception {
        jvmDefaultZone.setJvmDefaultZone(zoneId);
        JsonNode body = mapper.readTree(eventScheduledToArriveAt("2026-07-21T00:00:00Z"));

        service.upsert(body);

        assertThat(upsertedSetFields()).containsEntry("arrivalDate", LocalDate.of(2026, 7, 21));
    }

    @Test
    void upsert_shouldRejectAsNonRetryable_whenScheduledOccurrenceDateTimeHasNoTime() throws Exception {
        JsonNode body = mapper.readTree(eventScheduledToArriveAt("2026-07-21"));

        assertThatThrownBy(() -> service.upsert(body))
            .isInstanceOf(SqsNonRetryableException.class)
            .hasMessageContaining("scheduledOccurrenceDateTime")
            .hasMessageContaining("agg-1");
    }

    @Test
    void upsert_shouldPutAnAggregateVersionLessThanFilterOnTheUpsertQuery() throws Exception {
        JsonNode body = mapper.readTree(fullNotificationEdited(1));

        service.upsert(body);

        ArgumentCaptor<Query> queryCaptor = ArgumentCaptor.forClass(Query.class);
        verify(mongoTemplate).upsert(queryCaptor.capture(), any(Update.class), eq(AggregatedNotification.class));
        Document versionFilter = queryCaptor.getValue().getQueryObject().get("aggregateVersion", Document.class);
        assertThat(versionFilter).containsEntry("$lt", 1L);
    }

    @Test
    void upsert_shouldReturnStored_whenTheUpsertSucceeds() throws Exception {
        JsonNode body = mapper.readTree(fullNotificationEdited(3));

        assertThat(service.upsert(body)).isEqualTo(NotificationUpsertService.Outcome.STORED);
    }

    @Test
    void upsert_shouldReturnSkippedStale_whenUpsertThrowsDuplicateKeyException() throws Exception {
        JsonNode body = mapper.readTree(fullNotificationEdited(3));
        when(mongoTemplate.upsert(any(Query.class), any(Update.class), eq(AggregatedNotification.class)))
            .thenThrow(new DuplicateKeyException("E11000 duplicate key error collection: notifications"));

        assertThat(service.upsert(body)).isEqualTo(NotificationUpsertService.Outcome.SKIPPED_STALE);
    }

    @Test
    void upsert_shouldLogTheReferenceAndVersionUnderAFixedMessage_whenTheUpsertSucceeds() throws Exception {
        JsonNode body = mapper.readTree(
            fullNotificationEdited(NotificationEventEnvelope.PREFIXED_AGGREGATE_ID, 3));

        List<ILoggingEvent> lines = loggedBy(NotificationUpsertService.class, () -> service.upsert(body));

        assertThat(loggedLinesOf(lines)).containsExactly(new LoggedLine(
            Level.INFO,
            "Upserted aggregated notification",
            Map.of(
                "event.reference", NotificationEventEnvelope.DEFAULT_AGGREGATE_ID,
                "tenant.message", "aggregateVersion 3")));
    }

    @Test
    void upsert_shouldLogTheReferenceAndBothVersionsUnderAFixedMessage_whenTheEventIsStale() throws Exception {
        JsonNode body = mapper.readTree(
            fullNotificationEdited(NotificationEventEnvelope.PREFIXED_AGGREGATE_ID, 3));
        when(mongoTemplate.upsert(any(Query.class), any(Update.class), eq(AggregatedNotification.class)))
            .thenThrow(new DuplicateKeyException("E11000 duplicate key error collection: notifications"));
        AggregatedNotification stored = AggregatedNotification.builder()
            .aggregateId(NotificationEventEnvelope.DEFAULT_AGGREGATE_ID)
            .aggregateVersion(5L)
            .build();
        when(mongoTemplate.findOne(any(Query.class), eq(AggregatedNotification.class))).thenReturn(stored);

        List<ILoggingEvent> lines = loggedBy(NotificationUpsertService.class, () -> service.upsert(body));

        assertThat(loggedLinesOf(lines)).containsExactly(new LoggedLine(
            Level.INFO,
            "Skipped stale event",
            Map.of(
                "event.reference", NotificationEventEnvelope.DEFAULT_AGGREGATE_ID,
                "tenant.message", "aggregateVersion 3, storedAggregateVersion 5")));
    }

    @Test
    void upsert_shouldLogTheBareReferenceUnderAFixedMessage_whenTheCommodityComesFromTheCommonName()
            throws Exception {
        JsonNode body = mapper.readTree(
            commonNameOnlyEdited(NotificationEventEnvelope.PREFIXED_AGGREGATE_ID, 4));

        List<ILoggingEvent> lines = loggedBy(NotificationUpsertService.class, () -> service.upsert(body));

        assertThat(loggedLinesOf(lines)).containsExactly(
            new LoggedLine(
                Level.INFO,
                "No trade-line description, dashboard commodity taken from commonName",
                Map.of(
                    "event.reference", NotificationEventEnvelope.DEFAULT_AGGREGATE_ID,
                    "tenant.message", "aggregateVersion 4")),
            new LoggedLine(
                Level.INFO,
                "Upserted aggregated notification",
                Map.of(
                    "event.reference", NotificationEventEnvelope.DEFAULT_AGGREGATE_ID,
                    "tenant.message", "aggregateVersion 4")));
    }

    @Test
    void upsert_shouldSetVersionLastUpdatedAndOrganisation_whenLifecycleEventHasNoData() throws Exception {
        JsonNode body = mapper.readTree(
            NotificationEventEnvelope.headerOnly("agg-1", 2, ORGANISATION_ID));

        service.upsert(body);

        Document setFields = upsertedSetFields();
        assertThat(setFields).containsOnlyKeys("aggregateVersion", "lastUpdated", "organisationId");
        assertThat(upsertedUnsetFields()).isNull();
    }

    @Test
    void upsert_shouldStoreOriginCountrySubdivisionCode_whenFunctionIs106() throws Exception {
        JsonNode body = mapper.readTree(eventFromTheCanaryIslandsWithAnotherSubDivisionListedFirst());

        service.upsert(body);

        Document setFields = upsertedSetFields();
        assertThat(setFields).containsEntry("originCountry", "ES")
            .containsEntry("originCountrySubdivisionCode", "ES-CN")
            .doesNotContainValue("ES-12345");
    }

    @Test
    void upsert_shouldStoreCommodityFromTradeLineDescription() throws Exception {
        JsonNode body = mapper.readTree(NotificationEventEnvelope.withData(
            NotificationEventEnvelope.DEFAULT_AGGREGATE_ID,
            1,
            ORGANISATION_ID,
            NotificationEventEnvelope.NOTIFICATION_EDITED,
            """
            {
              "specifiedConsignment": {
                "includedConsignmentItem": [{
                  "includedTradeLineItem": [{
                    "description": ["Live bovine animals"],
                    "commonName": "Domestic cattle"
                  }]
                }]
              }
            }
            """));

        service.upsert(body);

        assertThat(upsertedSetFields()).containsEntry("commodity", "Live bovine animals");
    }

    @Test
    void upsert_shouldStoreCommodityFromCommonName_whenDescriptionMissing() throws Exception {
        JsonNode body = mapper.readTree(
            commonNameOnlyEdited(NotificationEventEnvelope.DEFAULT_AGGREGATE_ID, 1));

        service.upsert(body);

        assertThat(upsertedSetFields()).containsEntry("commodity", "Domestic cattle");
    }

    @Test
    void upsert_shouldClearSubdivisionCode_whenOriginIsAWholeCountry() throws Exception {
        JsonNode body = mapper.readTree(fullNotificationEdited(1));

        service.upsert(body);

        Document setFields = upsertedSetFields();
        Document unsetFields = upsertedUnsetFields();
        assertThat(setFields).containsEntry("originCountry", "GB")
            .doesNotContainKey("originCountrySubdivisionCode");
        assertThat(unsetFields).containsKey("originCountrySubdivisionCode");
    }

    private Document upsertedSetFields() {
        return lastUpsertUpdateDocument(mongoTemplate).get("$set", Document.class);
    }

    private Document upsertedUnsetFields() {
        return lastUpsertUpdateDocument(mongoTemplate).get("$unset", Document.class);
    }

    private static String eventFromTheCanaryIslandsWithAnotherSubDivisionListedFirst() {
        return NotificationEventEnvelope.withData(
            NotificationEventEnvelope.DEFAULT_AGGREGATE_ID,
            1,
            ORGANISATION_ID,
            NotificationEventEnvelope.NOTIFICATION_EDITED,
            """
            {
              "specifiedConsignment": {
                "originCountry": {
                  "code": { "value": "ES" },
                  "subordinateTradeCountrySubDivision": [
                    { "functionTypeCode": { "content": "44" } },
                    {
                      "identifier": "ES-CN",
                      "urlId": "https://refdata.tbc.defra.gov.uk/country_subdivisions",
                      "functionTypeCode": { "content": "106" }
                    }
                  ],
                  "regionOfOriginCode": "ES-12345"
                }
              }
            }
            """);
    }

    private static String eventScheduledToArriveAt(String scheduledOccurrenceDateTime) {
        return NotificationEventEnvelope.withData(
            NotificationEventEnvelope.DEFAULT_AGGREGATE_ID,
            1,
            ORGANISATION_ID,
            NotificationEventEnvelope.NOTIFICATION_EDITED,
            """
            {
              "specifiedConsignment": {
                "mainCarriageLogisticsTransportMovement": [
                  { "arrivalEvent": [{ "scheduledOccurrenceDateTime": "%s" }] }
                ]
              }
            }
            """
                .formatted(scheduledOccurrenceDateTime));
    }

    private static String fullNotificationEdited(long version) {
        return fullNotificationEdited(NotificationEventEnvelope.DEFAULT_AGGREGATE_ID, version);
    }

    private static String fullNotificationEdited(String aggregateId, long version) {
        return NotificationEventEnvelope.withData(
            aggregateId,
            version,
            ORGANISATION_ID,
            NotificationEventEnvelope.NOTIFICATION_EDITED,
            NOTIFICATION_EDITED_DATA);
    }

    private static String commonNameOnlyEdited(String aggregateId, long version) {
        return NotificationEventEnvelope.withData(
            aggregateId,
            version,
            ORGANISATION_ID,
            NotificationEventEnvelope.NOTIFICATION_EDITED,
            """
            {
              "specifiedConsignment": {
                "includedConsignmentItem": [{
                  "includedTradeLineItem": [{
                    "commonName": "Domestic cattle"
                  }]
                }]
              }
            }
            """);
    }

    private static final String NOTIFICATION_EDITED_DATA = """
        {
          "exchangedDocument": {
            "identifier": "GBN-AG-26-001",
            "notificationStatusCode": "DRAFT",
            "issueDateTime": "2026-08-19T10:00:00Z"
          },
          "specifiedConsignment": {
            "originCountry": { "code": { "value": "GB" } },
            "mainCarriageLogisticsTransportMovement": [
              { "arrivalEvent": [{ "scheduledOccurrenceDateTime": "2026-08-20T00:00:00Z" }] }
            ],
            "includedConsignmentItem": [
              { "includedTradeLineItem": [
                  { "applicableClassification": [{ "classCode": { "value": "01059900" } }] }
              ]}
            ]
          }
        }
        """;
}
