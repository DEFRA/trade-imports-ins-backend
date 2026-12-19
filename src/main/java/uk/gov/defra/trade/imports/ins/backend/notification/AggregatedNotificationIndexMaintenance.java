package uk.gov.defra.trade.imports.ins.backend.notification;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.IndexOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Component;
import uk.gov.defra.trade.imports.ins.backend.logging.LogFields;
import uk.gov.defra.trade.imports.ins.backend.logging.NamedValuesText;

/**
 * Drops the legacy {@code status_sort_fields} index so Spring Data can create
 * {@link AggregatedNotification#ORGANISATION_STATUS_SORT_INDEX} on existing databases.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AggregatedNotificationIndexMaintenance implements InitializingBean {

    public static final String LEGACY_STATUS_SORT_INDEX = "status_sort_fields";

    private final MongoTemplate mongoTemplate;

    @Value("${notification.delete-missing-organisation-id-at-startup:true}")
    private boolean deleteMissingOrganisationIdAtStartup;

    @Override
    public void afterPropertiesSet() {
        IndexOperations indexOps = mongoTemplate.indexOps(AggregatedNotification.class);
        try {
            indexOps.dropIndex(LEGACY_STATUS_SORT_INDEX);
            LogFields.withTenantMessage(
                    log.atInfo(), NamedValuesText.of("index", LEGACY_STATUS_SORT_INDEX))
                .log("Dropped legacy Mongo index");
        } catch (RuntimeException exception) {
            LogFields.withTenantMessage(
                    log.atDebug(), NamedValuesText.of("index", LEGACY_STATUS_SORT_INDEX))
                .setCause(exception)
                .log("No legacy index to drop");
        }

        if (deleteMissingOrganisationIdAtStartup) {
            long removed = deleteNotificationsWithoutOrganisationId();
            if (removed > 0) {
                LogFields.withTenantMessage(
                        log.atInfo(),
                        NamedValuesText.of(
                            "removed", removed,
                            "missingField", AggregatedNotification.ORGANISATION_ID_FIELD))
                    .log("Removed aggregated notifications with no organisation at startup");
            }
        }
    }

    long deleteNotificationsWithoutOrganisationId() {
        Query withoutOrganisationId =
            Query.query(
                new Criteria()
                    .orOperator(
                        Criteria.where(AggregatedNotification.ORGANISATION_ID_FIELD).isNull(),
                        Criteria.where(AggregatedNotification.ORGANISATION_ID_FIELD).is("")));
        return mongoTemplate
            .remove(withoutOrganisationId, AggregatedNotification.class)
            .getDeletedCount();
    }
}