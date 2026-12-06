package uk.gov.defra.trade.imports.ins.backend.notification;

/** The notification reference a queue message's aggregate ID carries. */
public final class NotificationReference {

  private static final String AGGREGATE_ID_PREFIX = "Imports.Notification.GBN-AG.";

  private NotificationReference() {}

  /**
   * The reference an aggregate ID names.
   *
   * @param aggregateId the aggregate ID, or null
   * @return the aggregate ID without its routing prefix, the aggregate ID itself when it has none,
   *     or null when the aggregate ID is null
   */
  public static String fromAggregateId(String aggregateId) {
    if (aggregateId != null && aggregateId.startsWith(AGGREGATE_ID_PREFIX)) {
      return aggregateId.substring(AGGREGATE_ID_PREFIX.length());
    }
    return aggregateId;
  }
}
