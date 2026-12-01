package org.folio.event.handler;

import static org.folio.StorageTestSuite.KAFKA_ENV_VALUE;
import static org.folio.StorageTestSuite.checkKafkaEventSent;
import static org.folio.StorageTestSuite.sendKafkaRecord;
import static org.folio.models.TableNames.PO_LINE_TABLE;
import static org.folio.models.TableNames.PURCHASE_ORDER_TABLE;
import static org.folio.rest.persist.PostgresClient.convertToPsqlStandard;
import static org.folio.services.calendar.CalendarMatchProducer.CALENDAR_MATCH_TOPIC;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.folio.StorageTestSuite;
import org.folio.okapi.common.XOkapiHeaders;
import org.folio.rest.impl.TestBase;
import org.folio.rest.jaxrs.model.CalendarMatch;
import org.folio.rest.jaxrs.model.CalendarMatchEvent;
import org.folio.rest.jaxrs.model.CalendarTriggerEvent;
import org.folio.rest.jaxrs.model.CalendarTriggerRule;
import org.folio.rest.persist.DBClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import io.vertx.core.Future;
import io.vertx.core.json.Json;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Tuple;

public class CalendarTriggerConsumerTest extends TestBase {

  private static final String TRIGGER_EVENT_TOPIC = KAFKA_ENV_VALUE + ".Default.diku.NOTIFICATION_CALENDAR_TRIGGER";
  private static final String SCHEMA = convertToPsqlStandard(TENANT_NAME);
  private static final long MATCH_TIMEOUT_MS = 60_000;
  private static final Duration POLL_TIMEOUT = Duration.ofSeconds(2);
  private static final String TODAY = "2099-05-01";
  private static final String IN_A_WEEK = "2099-05-08";
  private static final String NOT_A_TARGET_DATE = "2099-05-02";
  public static final String TENANT_ID = "diku";

  private final Set<String> orderIds = new HashSet<>();
  private final Set<String> lineIds = new HashSet<>();
  private final List<CalendarMatchEvent> received = new ArrayList<>();

  @AfterEach
  void cleanUp() throws Exception {
    var client = new DBClient(StorageTestSuite.getVertx(), TENANT_NAME);
    for (var id : lineIds) {
      await(client.getPgClient().execute("DELETE FROM %s.%s WHERE id = $1".formatted(SCHEMA, PO_LINE_TABLE),
        Tuple.of(UUID.fromString(id))));
    }
    for (var id : orderIds) {
      await(client.getPgClient().execute("DELETE FROM %s.%s WHERE id = $1".formatted(SCHEMA, PURCHASE_ORDER_TABLE),
        Tuple.of(UUID.fromString(id))));
    }
    lineIds.clear();
    orderIds.clear();
  }

  @Test
  void shouldPublishMatchesForOrdersAndPoLinesAndIgnoreEventsForOtherModules() throws Exception {
    var reviewDue = insertOrder("Open", ongoing().put("reviewDate", TODAY));
    var renewalDue = insertOrder("Closed", ongoing().put("isSubscription", true).put("renewalDate", IN_A_WEEK));
    var reviewPeriodOpen = insertOrder("Pending", ongoing().put("isSubscription", true)
      .put("renewalDate", "2099-05-31").put("reviewPeriod", 30));
    insertOrder("Open", ongoing().put("reviewDate", NOT_A_TARGET_DATE));
    var lineEnding = insertPoLine(reviewDue, TODAY);
    insertPoLine(reviewDue, NOT_A_TARGET_DATE);

    CalendarTriggerEvent ordersTrigger = triggerEvent("mod-orders-storage");
    CalendarTriggerEvent invoicesTrigger = triggerEvent("mod-invoice-storage");
    sendTriggerEvent(invoicesTrigger);
    sendTriggerEvent(ordersTrigger);

    List<CalendarMatchEvent> matchEvents = awaitMatchEvents(ordersTrigger.getId(), 4);
    matchEvents.forEach(event -> {
      assertEquals(TENANT_ID, event.getTenant());
      assertEquals("mod-orders-storage", event.getSourceModule());
      assertEquals(TODAY, event.getBusinessDate());
    });
    Map<String, String> matches = matchEvents.stream()
      .flatMap(event -> event.getMatches().stream())
      .filter(match -> orderIds.contains(match.getRecordId()) || lineIds.contains(match.getRecordId()))
      .collect(Collectors.toMap(CalendarMatch::getRecordId, CalendarMatch::getIntent));
    assertEquals(Map.of(
      reviewDue, "OrderReviewDue",
      renewalDue, "OrderRenewalDue",
      reviewPeriodOpen, "OrderReviewPeriodOpen",
      lineEnding, "POLSubscriptionEnding"), matches);
    assertTrue(matchEvents(invoicesTrigger.getId()).isEmpty(), "a trigger for another module publishes nothing");
  }

  @Test
  void shouldGiveSameMatchesWhenTriggerIsReplayed() throws Exception {
    var orderId = insertOrder("Open", ongoing().put("reviewDate", TODAY));
    var lineId = insertPoLine(orderId, TODAY);

    var triggerEvent = triggerEvent("mod-orders-storage");
    sendTriggerEvent(triggerEvent);
    var firstRun = ownMatches(awaitMatchEvents(triggerEvent.getId(), 2));
    sendTriggerEvent(triggerEvent);
    var all = awaitMatchEvents(triggerEvent.getId(), 4);

    assertEquals(Set.of(orderId, lineId), firstRun);
    assertEquals(4, all.size());
    assertEquals(firstRun, ownMatches(all.subList(2, 4)));
  }

  private Set<String> ownMatches(List<CalendarMatchEvent> events) {
    return events.stream().flatMap(event -> event.getMatches().stream())
      .map(CalendarMatch::getRecordId)
      .filter(id -> orderIds.contains(id) || lineIds.contains(id))
      .collect(Collectors.toSet());
  }

  private String insertOrder(String workflowStatus, JsonObject ongoing) throws Exception {
    var order = new JsonObject()
      .put("id", UUID.randomUUID().toString())
      .put("poNumber", "CALE" + System.nanoTime())
      .put("orderType", "Ongoing")
      .put("workflowStatus", workflowStatus)
      .put("ongoing", ongoing);
    insert(PURCHASE_ORDER_TABLE, order);
    orderIds.add(order.getString("id"));
    return order.getString("id");
  }

  private String insertPoLine(String orderId, String subscriptionTo) throws Exception {
    var line = new JsonObject()
      .put("id", UUID.randomUUID().toString())
      .put("purchaseOrderId", orderId)
      .put("poLineNumber", "CALE" + System.nanoTime() + "-1")
      .put("titleOrPackage", "Calendar consumer test")
      .put("details", new JsonObject().put("subscriptionTo", subscriptionTo));
    insert(PO_LINE_TABLE, line);
    lineIds.add(line.getString("id"));
    return line.getString("id");
  }

  private void insert(String table, JsonObject json) throws Exception {
    var client = new DBClient(StorageTestSuite.getVertx(), TENANT_NAME);
    await(client.getPgClient().execute("INSERT INTO %s.%s (id, jsonb) VALUES ($1, $2::jsonb)".formatted(SCHEMA, table),
      Tuple.of(UUID.fromString(json.getString("id")), json)));
  }

  private static JsonObject ongoing() {
    return new JsonObject().put("interval", 123);
  }

  private static CalendarTriggerEvent triggerEvent(String targetModule) {
    return new CalendarTriggerEvent()
      .withId(UUID.randomUUID().toString())
      .withTenant(TENANT_ID)
      .withTargetModule(targetModule)
      .withBusinessDate(TODAY)
      .withRules(List.of(
        rule("OrderReviewDue"),
        rule("OrderRenewalDue"),
        rule("OrderReviewPeriodOpen", "2099-05-01"),
        rule("POLSubscriptionEnding"),
        rule("InvoicePaymentDue")));
  }

  private static CalendarTriggerRule rule(String intent, String... dates) {
    var targetDates = dates.length == 0 ? List.of(TODAY, IN_A_WEEK) : List.of(dates);
    return new CalendarTriggerRule().withIntent(intent).withTargetDates(targetDates);
  }

  private static void sendTriggerEvent(CalendarTriggerEvent event) {
    Map<String, String> headers =
      Map.of(XOkapiHeaders.TENANT, TENANT_ID, "x-folio-target-module", event.getTargetModule());
    sendKafkaRecord(TRIGGER_EVENT_TOPIC, event.getTargetModule(), Json.encode(event), headers);
  }

  private List<CalendarMatchEvent> awaitMatchEvents(String triggerEventId, int expectedCount) {
    long deadline = System.currentTimeMillis() + MATCH_TIMEOUT_MS;
    while (matchEvents(triggerEventId).size() < expectedCount && System.currentTimeMillis() < deadline) {
      readNewMatchEvents();
    }

    List<CalendarMatchEvent> events = matchEvents(triggerEventId);
    assertTrue(events.size() >= expectedCount, "expected " + expectedCount + " match events for trigger event "
      + triggerEventId + ", got " + events.size());
    return events;
  }

  private List<CalendarMatchEvent> matchEvents(String triggerEventId) {
    return received.stream()
      .filter(event -> triggerEventId.equals(event.getTriggerEventId()))
      .toList();
  }

  private void readNewMatchEvents() {
    checkKafkaEventSent(TENANT_ID, CALENDAR_MATCH_TOPIC, POLL_TIMEOUT)
      .forEach(value -> received.add(Json.decodeValue(value, CalendarMatchEvent.class)));
  }

  private static <T> T await(Future<T> future) throws Exception {
    return future.toCompletionStage().toCompletableFuture().get(30, TimeUnit.SECONDS);
  }

}
