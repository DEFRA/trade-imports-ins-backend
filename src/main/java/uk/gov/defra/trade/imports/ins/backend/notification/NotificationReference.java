package uk.gov.defra.trade.imports.ins.backend.notification;

final class NotificationReference {

  private static final String AGGREGATE_ID_PREFIX = "Imports.Notification.GBN-AG.";

  private NotificationReference() {}

  static String fromAggregateId(String aggregateId) {
    if (aggregateId != null && aggregateId.startsWith(AGGREGATE_ID_PREFIX)) {
      return aggregateId.substring(AGGREGATE_ID_PREFIX.length());
    }
    return aggregateId;
  }
}
