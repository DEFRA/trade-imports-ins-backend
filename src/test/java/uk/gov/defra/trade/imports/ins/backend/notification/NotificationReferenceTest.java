package uk.gov.defra.trade.imports.ins.backend.notification;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class NotificationReferenceTest {

  @Test
  void fromAggregateId_shouldReturnTheBareReference_whenTheAggregateIdHasThePrefix() {
    assertThat(
            NotificationReference.fromAggregateId("Imports.Notification.GBN-AG.CHEDA.GB.2026.1234567"))
        .isEqualTo("CHEDA.GB.2026.1234567");
  }

  @Test
  void fromAggregateId_shouldReturnTheAggregateIdUnchanged_whenItHasNoPrefix() {
    assertThat(NotificationReference.fromAggregateId("CHEDA.GB.2026.1234567"))
        .isEqualTo("CHEDA.GB.2026.1234567");
  }

  @Test
  void fromAggregateId_shouldReturnNull_whenTheAggregateIdIsNull() {
    assertThat(NotificationReference.fromAggregateId(null)).isNull();
  }
}
