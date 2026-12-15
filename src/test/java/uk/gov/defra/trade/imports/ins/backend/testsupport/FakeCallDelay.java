package uk.gov.defra.trade.imports.ins.backend.testsupport;

import static org.awaitility.Awaitility.await;

import java.time.Duration;

public final class FakeCallDelay {

  private FakeCallDelay() {}

  public static void delayFakeCallByTwentyMillis() {
    await().pollDelay(Duration.ofMillis(20)).until(() -> true);
  }
}
