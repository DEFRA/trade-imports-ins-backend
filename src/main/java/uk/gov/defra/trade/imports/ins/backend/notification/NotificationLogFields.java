package uk.gov.defra.trade.imports.ins.backend.notification;

import org.slf4j.spi.LoggingEventBuilder;
import uk.gov.defra.trade.imports.ins.backend.logging.LogFields;

/**
 * The log fields a line about one notification carries, and the names of the values its
 * {@code tenant.message} holds.
 */
public final class NotificationLogFields {

  public static final String SQS_MESSAGE_ID = "sqsMessageId";
  public static final String EVENT_TYPE = "eventType";
  public static final String AGGREGATE_VERSION = "aggregateVersion";
  public static final String STORED_AGGREGATE_VERSION = "storedAggregateVersion";

  private NotificationLogFields() {}

  /**
   * Adds the notification reference the aggregate ID names to the line.
   *
   * @param line the line to add the field to
   * @param aggregateId the aggregate ID, or null
   * @return the line
   */
  public static LoggingEventBuilder withNotification(LoggingEventBuilder line, String aggregateId) {
    return LogFields.withReference(line, NotificationReference.fromAggregateId(aggregateId));
  }
}
