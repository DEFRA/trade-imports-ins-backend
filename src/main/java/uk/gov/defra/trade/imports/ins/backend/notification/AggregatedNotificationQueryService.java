package uk.gov.defra.trade.imports.ins.backend.notification;

import io.micrometer.core.annotation.Timed;
import java.util.List;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import uk.gov.defra.trade.imports.ins.backend.logging.LogFields;
import uk.gov.defra.trade.imports.ins.backend.logging.NamedValuesText;

@Slf4j
@Service
public class AggregatedNotificationQueryService {

    private static final String DELETED_STATUS = "DELETED";

    private final AggregatedNotificationRepository repository;
    private final int listPageSize;

    public AggregatedNotificationQueryService(
        AggregatedNotificationRepository repository,
        @Value("${notification.list.page-size}") int listPageSize) {
        this.repository = repository;
        this.listPageSize = listPageSize;
    }

    @Timed("service.findOrganisationPage.time")
    public AggregatedNotificationPageResponse findOrganisationPage(
        int page, String sort, String referenceNumber, String organisationId) {
        Pageable pageable = PageRequest.of(page - 1, listPageSize, AggregatedNotificationSort.toSort(sort));

        String trimmedReference = StringUtils.trimToNull(referenceNumber);
        if (trimmedReference != null) {
            LogFields.withReference(
                    log.atDebug().addKeyValue(LogFields.TENANT_ID, organisationId),
                    trimmedReference)
                .log("Fetching notification by reference");
            Optional<AggregatedNotification> match =
                repository.findByReferenceNumberAndOrganisationIdAndStatusNot(
                    trimmedReference, organisationId, DELETED_STATUS);
            return AggregatedNotificationPageResponse.from(
                asSingleFirstPage(match, pageable));
        }

        LogFields.withTenantMessage(
                log.atDebug().addKeyValue(LogFields.TENANT_ID, organisationId),
                NamedValuesText.of("page", page, "size", listPageSize, "sort", sort))
            .log("Fetching notifications page");
        Page<AggregatedNotification> result =
            repository.findAllByOrganisationIdAndStatusNot(organisationId, DELETED_STATUS, pageable);
        return AggregatedNotificationPageResponse.from(result);
    }

    private static Page<AggregatedNotification> asSingleFirstPage(
        Optional<AggregatedNotification> match, Pageable pageable) {
        Pageable firstPage = PageRequest.of(0, pageable.getPageSize(), pageable.getSort());
        return match
            .<Page<AggregatedNotification>>map(
                notification -> new PageImpl<>(List.of(notification), firstPage, 1))
            .orElseGet(() -> Page.empty(firstPage));
    }
}
