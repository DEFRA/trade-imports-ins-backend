package uk.gov.defra.trade.imports.ins.backend.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static uk.gov.defra.trade.imports.ins.backend.testsupport.CapturedLogs.assertOneLineWithFields;
import static uk.gov.defra.trade.imports.ins.backend.testsupport.CapturedLogs.assertOneLineWithFieldsAndCause;
import static uk.gov.defra.trade.imports.ins.backend.testsupport.CapturedLogs.loggedBy;
import static uk.gov.defra.trade.imports.ins.backend.testsupport.CapturedLogs.loggedLinesOf;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.mongodb.client.result.DeleteResult;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.IndexOperations;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.test.util.ReflectionTestUtils;
import uk.gov.defra.trade.imports.ins.backend.testsupport.CapturedLogs.LoggedLine;

@ExtendWith(MockitoExtension.class)
class AggregatedNotificationIndexMaintenanceTest {

    @Mock
    private MongoTemplate mongoTemplate;

    @Mock
    private IndexOperations indexOperations;

    private AggregatedNotificationIndexMaintenance maintenance;

    @BeforeEach
    void setup() {
        when(mongoTemplate.indexOps(AggregatedNotification.class)).thenReturn(indexOperations);
        maintenance = new AggregatedNotificationIndexMaintenance(mongoTemplate);
    }

    @Test
    void afterPropertiesSet_shouldDropLegacyIndex_whenStartupRuns() {
        ReflectionTestUtils.setField(maintenance, "deleteMissingOrganisationIdAtStartup", false);

        List<ILoggingEvent> lines =
            loggedBy(AggregatedNotificationIndexMaintenance.class, maintenance::afterPropertiesSet);

        assertOneLineWithFields(
            lines,
            Level.INFO,
            "Dropped legacy Mongo index",
            Map.of("tenant.message", "index status_sort_fields"));
        verify(indexOperations).dropIndex(AggregatedNotificationIndexMaintenance.LEGACY_STATUS_SORT_INDEX);
        verify(mongoTemplate, never()).remove(any(Query.class), eq(AggregatedNotification.class));
    }

    @Test
    void afterPropertiesSet_shouldContinue_whenLegacyIndexDropFails() {
        ReflectionTestUtils.setField(maintenance, "deleteMissingOrganisationIdAtStartup", false);
        doThrow(new RuntimeException("no such index"))
            .when(indexOperations)
            .dropIndex(AggregatedNotificationIndexMaintenance.LEGACY_STATUS_SORT_INDEX);

        List<ILoggingEvent> lines = loggedBy(
            AggregatedNotificationIndexMaintenance.class, Level.DEBUG, maintenance::afterPropertiesSet);

        assertOneLineWithFieldsAndCause(
            lines,
            Level.DEBUG,
            "No legacy index to drop",
            Map.of("tenant.message", "index status_sort_fields"),
            RuntimeException.class,
            "no such index");
        verify(indexOperations).dropIndex(AggregatedNotificationIndexMaintenance.LEGACY_STATUS_SORT_INDEX);
    }

    @Test
    void afterPropertiesSet_shouldSkipOrganisationCleanup_whenDisabled() {
        ReflectionTestUtils.setField(maintenance, "deleteMissingOrganisationIdAtStartup", false);

        maintenance.afterPropertiesSet();

        verify(mongoTemplate, never()).remove(any(Query.class), eq(AggregatedNotification.class));
    }

    @Test
    void afterPropertiesSet_shouldRemoveNotificationsWithoutOrganisationId_whenEnabled() {
        ReflectionTestUtils.setField(maintenance, "deleteMissingOrganisationIdAtStartup", true);
        when(mongoTemplate.remove(any(Query.class), eq(AggregatedNotification.class)))
            .thenReturn(DeleteResult.acknowledged(2));

        List<ILoggingEvent> lines =
            loggedBy(AggregatedNotificationIndexMaintenance.class, maintenance::afterPropertiesSet);

        assertThat(loggedLinesOf(lines)).containsExactly(
            new LoggedLine(
                Level.INFO,
                "Dropped legacy Mongo index",
                Map.of("tenant.message", "index status_sort_fields")),
            new LoggedLine(
                Level.INFO,
                "Removed aggregated notifications with no organisation at startup",
                Map.of("tenant.message", "removed 2, missingField organisationId")));
        verify(mongoTemplate).remove(any(Query.class), eq(AggregatedNotification.class));
    }

    @Test
    void afterPropertiesSet_shouldNotLogRemoval_whenNothingDeleted() {
        ReflectionTestUtils.setField(maintenance, "deleteMissingOrganisationIdAtStartup", true);
        when(mongoTemplate.remove(any(Query.class), eq(AggregatedNotification.class)))
            .thenReturn(DeleteResult.acknowledged(0));

        maintenance.afterPropertiesSet();

        verify(mongoTemplate).remove(any(Query.class), eq(AggregatedNotification.class));
    }
}