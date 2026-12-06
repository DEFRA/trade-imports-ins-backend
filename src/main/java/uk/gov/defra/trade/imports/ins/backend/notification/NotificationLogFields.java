package uk.gov.defra.trade.imports.ins.backend.notification;

import org.slf4j.spi.LoggingEventBuilder;
import uk.gov.defra.trade.imports.ins.backend.logging.LogFields;
import uk.gov.defra.trade.imports.ins.backend.logging.NamedValuesText;

/** The log fields a line about one notification carries. */
public final class NotificationLogFields {

  private NotificationLogFields() {}

  /**
   * Adds the notification reference the aggregate ID names, and the named values as the tenant
   * message, to the line.
   *
   * @param line the line to add the fields to
   * @param aggregateId the aggregate ID, or null
   * @param namesAndValues alternating names and values, as {@link NamedValuesText#of} takes them
   * @return the line with its fields
   */
  public static LoggingEventBuilder withNotification(
      LoggingEventBuilder line, String aggregateId, Object... namesAndValues) {
    return LogFields.withTenantMessage(
        LogFields.withReference(line, NotificationReference.fromAggregateId(aggregateId)),
        NamedValuesText.of(namesAndValues));
  }
}
