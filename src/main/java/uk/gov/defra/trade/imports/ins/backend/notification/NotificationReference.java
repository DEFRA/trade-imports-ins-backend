package uk.gov.defra.trade.imports.ins.backend.notification;

final class NotificationReference {

  private NotificationReference() {}

  static String fromAggregateId(String aggregateId) {
    String aggregateIdPrefix = "Imports.Notification.GBN-AG.";
    if (aggregateId != null && aggregateId.startsWith(aggregateIdPrefix)) {
      return aggregateId.substring(aggregateIdPrefix.length());
    }
    return aggregateId;
  }
}
