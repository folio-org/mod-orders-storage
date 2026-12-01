package org.folio.dao.calendar;

import static org.folio.rest.jaxrs.model.PurchaseOrder.WorkflowStatus.OPEN;
import static org.folio.services.calendar.CalendarIntent.ORDER_RENEWAL_DUE;
import static org.folio.services.calendar.CalendarIntent.ORDER_REVIEW_DUE;
import static org.folio.services.calendar.CalendarIntent.ORDER_REVIEW_PERIOD_OPEN;
import static org.folio.services.calendar.CalendarIntent.POL_SUBSCRIPTION_ENDING;
import static org.folio.models.TableNames.PO_LINE_TABLE;
import static org.folio.models.TableNames.PURCHASE_ORDER_TABLE;
import static org.folio.rest.persist.PostgresClient.convertToPsqlStandard;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.folio.StorageTestSuite;
import org.folio.dbschema.ObjectMapperTool;
import org.folio.rest.impl.TestBase;
import org.folio.rest.jaxrs.model.CalendarMatch;
import org.folio.rest.jaxrs.model.Details;
import org.folio.rest.jaxrs.model.Metadata;
import org.folio.rest.jaxrs.model.Ongoing;
import org.folio.rest.jaxrs.model.PoLine;
import org.folio.rest.jaxrs.model.PoLine.PaymentStatus;
import org.folio.rest.jaxrs.model.PoLine.ReceiptStatus;
import org.folio.rest.jaxrs.model.PurchaseOrder;
import org.folio.rest.jaxrs.model.PurchaseOrder.OrderType;
import org.folio.rest.jaxrs.model.PurchaseOrder.WorkflowStatus;
import org.folio.rest.persist.DBClient;
import org.folio.services.calendar.CalendarIntent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Tuple;

public class CalendarMatchPostgresRepositoryTest extends TestBase {

  private static final String FIRST_ID = "00000000-0000-0000-0000-000000000000";
  private static final String SCHEMA = convertToPsqlStandard(TENANT_NAME);
  private static final String TARGET = "2099-03-08";
  private static final String OTHER_DATE = "2099-03-09";
  private static final AtomicInteger NUMBER = new AtomicInteger();

  private final Set<String> orderIds = new HashSet<>();
  private final Set<String> lineIds = new HashSet<>();
  private DBClient dbClient;
  private CalendarMatchPostgresRepository repository;

  @BeforeEach
  void setUp() {
    dbClient = new DBClient(StorageTestSuite.getVertx(), TENANT_NAME);
    repository = new CalendarMatchPostgresRepository();
  }

  @AfterEach
  void cleanUp() throws Exception {
    for (var id : lineIds) {
      await(dbClient.getPgClient().execute("DELETE FROM %s.%s WHERE id = $1".formatted(SCHEMA, PO_LINE_TABLE),
        Tuple.of(UUID.fromString(id))));
    }
    for (var id : orderIds) {
      await(dbClient.getPgClient().execute("DELETE FROM %s.%s WHERE id = $1".formatted(SCHEMA, PURCHASE_ORDER_TABLE),
        Tuple.of(UUID.fromString(id))));
    }
    lineIds.clear();
    orderIds.clear();
  }

  @Test
  void shouldMatchOngoingOrdersWithoutSubscriptionWhenReviewDateIsTargetDate() throws Exception {
    var reviewDue = insertOrder(ongoingOrder(OPEN, ongoing().withReviewDate(date(TARGET))));
    var subscriptionFalse = insertOrder(ongoingOrder(WorkflowStatus.PENDING,
      ongoing().withIsSubscription(false).withReviewDate(date(TARGET))));
    var subscriptionMissing = insertOrder(ongoingOrder(WorkflowStatus.CLOSED, ongoing().withReviewDate(date(TARGET))),
      json -> json.getJsonObject("ongoing").remove("isSubscription"));
    insertOrder(ongoingOrder(ongoing().withIsSubscription(true).withReviewDate(date(TARGET))));
    insertOrder(ongoingOrder(ongoing().withReviewDate(date(OTHER_DATE))));
    insertOrder(ongoingOrder(ongoing()));
    insertOrder(ongoingOrder(ongoing().withManualRenewal(true).withRenewalDate(date(TARGET))));
    insertOrder(oneTimeOrder().withOngoing(ongoing().withReviewDate(date(TARGET))));

    List<CalendarMatch> matches = matches(ORDER_REVIEW_DUE, TARGET, FIRST_ID, 100);

    assertEquals(Set.of(reviewDue, subscriptionFalse, subscriptionMissing), toRecordsIds(matches));
    matches.forEach(match -> {
      assertEquals(ORDER_REVIEW_DUE.getValue(), match.getIntent());
      assertEquals(ORDER_REVIEW_DUE.getEntityType(), match.getEntityType());
      assertEquals(TARGET, match.getTargetDate());
    });
  }

  @Test
  void shouldMatchOngoingSubscriptionOrdersOnlyByRenewalDate() throws Exception {
    var renewalDue = insertOrder(ongoingOrder(OPEN, ongoing().withIsSubscription(true).withRenewalDate(date(TARGET))));
    var closed = insertOrder(ongoingOrder(WorkflowStatus.CLOSED,
      ongoing().withIsSubscription(true).withRenewalDate(date(TARGET))));
    insertOrder(ongoingOrder(ongoing().withIsSubscription(false).withRenewalDate(date(TARGET))));
    insertOrder(ongoingOrder(ongoing().withRenewalDate(date(TARGET))),
      json -> json.getJsonObject("ongoing").remove("isSubscription"));
    insertOrder(ongoingOrder(ongoing().withIsSubscription(true).withReviewDate(date(TARGET))));
    insertOrder(ongoingOrder(ongoing().withIsSubscription(true).withRenewalDate(date(OTHER_DATE))));
    insertOrder(oneTimeOrder().withOngoing(ongoing().withIsSubscription(true).withRenewalDate(date(TARGET))));

    var matches = matches(ORDER_RENEWAL_DUE, TARGET, FIRST_ID, 100);

    assertEquals(Set.of(renewalDue, closed), toRecordsIds(matches));
    matches.forEach(match -> assertEquals("OrderRenewalDue", match.getIntent()));
  }

  @Test
  void shouldMatchOrdersWhenRenewalDateMinusReviewPeriodIsTargetDate() throws Exception {
    String targetDate = "2099-03-08";
    String orderId = insertOrder(ongoingOrder(subscription("2099-04-07", 30)));
    insertOrder(ongoingOrder(subscription("2099-04-07", 29)));
    insertOrder(ongoingOrder(subscription("2099-03-08", 0)));
    insertOrder(ongoingOrder(subscription("2099-04-07", null)));
    insertOrder(ongoingOrder(subscription("2099-04-07", 30)),
      json -> json.getJsonObject("ongoing").put("reviewPeriod", "thirty"));
    insertOrder(ongoingOrder(subscription("2099-04-07", 30)),
      json -> json.getJsonObject("ongoing").put("renewalDate", "soon"));
    insertOrder(ongoingOrder(subscription("2099-04-07", 30).withIsSubscription(false)));
    insertOrder(oneTimeOrder().withOngoing(subscription("2099-04-07", 30)));

    List<CalendarMatch> matches = matches(ORDER_REVIEW_PERIOD_OPEN, targetDate, FIRST_ID, 100);

    assertEquals(Set.of(orderId), toRecordsIds(matches));
    matches.forEach(match -> {
      assertEquals("OrderReviewPeriodOpen", match.getIntent());
      assertEquals("order", match.getEntityType());
      assertEquals(targetDate, match.getTargetDate());
    });
  }

  @Test
  void shouldMatchAnyOfSeveralTargetDates() throws Exception {
    var first = insertOrder(ongoingOrder(ongoing().withReviewDate(date(TARGET))));
    var second = insertOrder(ongoingOrder(ongoing().withReviewDate(date(OTHER_DATE))));
    insertOrder(ongoingOrder(ongoing().withReviewDate(date("2099-03-10"))));

    var matches = await(repository.getMatches(ORDER_REVIEW_DUE, List.of(TARGET, OTHER_DATE), FIRST_ID, 100, dbClient));

    assertEquals(Set.of(first, second), toRecordsIds(matches));
  }

  @Test
  void shouldFillOrderMatchPayloadFields() throws Exception {
    var assignee = UUID.randomUUID().toString();
    var creator = UUID.randomUUID().toString();
    var unitIds = List.of(UUID.randomUUID().toString(), UUID.randomUUID().toString());
    var order = ongoingOrder(ongoing().withReviewDate(date(TARGET)))
      .withAssignedTo(assignee)
      .withAcqUnitIds(unitIds)
      .withMetadata(new Metadata().withCreatedByUserId(creator));
    var id = insertOrder(order);

    CalendarMatch match = single(matches(ORDER_REVIEW_DUE, TARGET, FIRST_ID, 100), id);

    assertEquals(creator, match.getCreatedByUserId());
    assertEquals(order.getPoNumber(), match.getIdentifiers().getAdditionalProperties().get("poNumber"));
    assertEquals(List.of(assignee), match.getAssigneeUserIds());
    assertEquals(unitIds, match.getAcqUnitIds());
  }

  @Test
  void shouldReturnEmptyAssigneesAndUnitsWhenOrderHasNone() throws Exception {
    var id = insertOrder(ongoingOrder(ongoing().withReviewDate(date(TARGET))));

    var match = single(matches(ORDER_REVIEW_DUE, TARGET, FIRST_ID, 100), id);

    assertTrue(match.getAssigneeUserIds().isEmpty());
    assertTrue(match.getAcqUnitIds().isEmpty());
  }

  @Test
  void shouldMatchAnyPoLineWhenSubscriptionToIsTargetDate() throws Exception {
    var orderId = insertOrder(ongoingOrder(ongoing()));
    var regular = insertLine(line(orderId, date(TARGET)));
    var packageLine = insertLine(line(orderId, date(TARGET)).withIsPackage(true));
    var linkedToPackage = insertLine(line(orderId, date(TARGET)).withPackagePoLineId(packageLine));
    insertLine(line(orderId, date(OTHER_DATE)));
    insertLine(line(orderId, null));
    var oneTimeOrder = insertOrder(oneTimeOrder());
    var oneTimeLine = insertLine(line(oneTimeOrder, date(TARGET)));

    List<CalendarMatch> matches = matches(POL_SUBSCRIPTION_ENDING, TARGET, FIRST_ID, 100);

    assertEquals(Set.of(regular, packageLine, linkedToPackage, oneTimeLine),
      toRecordsIds(matches));
    matches.forEach(match -> {
      assertEquals(POL_SUBSCRIPTION_ENDING.getValue(), match.getIntent());
      assertEquals(POL_SUBSCRIPTION_ENDING.getEntityType(), match.getEntityType());
      assertEquals(TARGET, match.getTargetDate());
    });
  }

  @Test
  void shouldFillPoLineMatchPayloadFieldsFromLineAndParentOrder() throws Exception {
    var assigneeId = UUID.randomUUID().toString();
    var unitIds = List.of(UUID.randomUUID().toString());
    var orderCreator = UUID.randomUUID().toString();
    var lineCreator = UUID.randomUUID().toString();
    String orderId = insertOrder(ongoingOrder(ongoing())
      .withAssignedTo(assigneeId)
      .withAcqUnitIds(unitIds)
      .withMetadata(new Metadata().withCreatedByUserId(orderCreator)));
    PoLine poLine = line(orderId, date(TARGET)).withMetadata(new Metadata().withCreatedByUserId(lineCreator));
    String lineId = insertLine(poLine);

    CalendarMatch match = single(matches(POL_SUBSCRIPTION_ENDING, TARGET, FIRST_ID, 100), lineId);

    assertEquals(lineCreator, match.getCreatedByUserId());
    assertEquals(orderId, match.getParentId());
    assertEquals(poLine.getPoLineNumber(), match.getIdentifiers().getAdditionalProperties().get("poLineNumber"));
    assertEquals(poLine.getTitleOrPackage(), match.getIdentifiers().getAdditionalProperties().get("titleOrPackage"));
    assertEquals(List.of(assigneeId), match.getAssigneeUserIds());
    assertEquals(unitIds, match.getAcqUnitIds());
  }

  @Test
  void shouldReturnEveryMatchOnceInIdOrderWhenPaging() throws Exception {
    var expectedOrdersIds = new ArrayList<String>();
    for (int i = 0; i < 5; i++) {
      expectedOrdersIds.add(insertOrder(ongoingOrder(ongoing().withReviewDate(date(TARGET)))));
    }
    expectedOrdersIds.sort(String::compareTo);

    var collected = new ArrayList<String>();
    var pageSizes = new ArrayList<Integer>();
    var afterId = FIRST_ID;
    List<CalendarMatch> page;
    do {
      page = await(repository.getMatches(ORDER_REVIEW_DUE, List.of(TARGET), afterId, 2, dbClient));
      pageSizes.add(page.size());
      page.stream().map(CalendarMatch::getRecordId).filter(orderIds::contains).forEach(collected::add);
      if (!page.isEmpty()) {
        afterId = page.getLast().getRecordId();
      }
    } while (page.size() == 2);

    assertEquals(expectedOrdersIds, collected);
    assertEquals(collected.size(), new HashSet<>(collected).size());
    assertTrue(pageSizes.stream().allMatch(size -> size <= 2));
  }

  @Test
  void shouldPageThroughPoLinesAndReviewPeriodIntent() throws Exception {
    var orderId = insertOrder(ongoingOrder(subscription("2099-04-07", 30)));
    var lines = new ArrayList<String>();
    for (int i = 0; i < 3; i++) {
      lines.add(insertLine(line(orderId, date(TARGET))));
    }
    lines.sort(String::compareTo);

    var firstPage = matches(POL_SUBSCRIPTION_ENDING, TARGET, FIRST_ID, 1000).stream()
      .map(CalendarMatch::getRecordId).filter(lineIds::contains).toList();
    var afterFirst = matches(POL_SUBSCRIPTION_ENDING, TARGET, lines.getFirst(), 1000).stream()
      .map(CalendarMatch::getRecordId).filter(lineIds::contains).toList();
    var reviewPeriodAfterOrder = matches(ORDER_REVIEW_PERIOD_OPEN, "2099-03-08", orderId, 1000);

    assertEquals(lines, firstPage);
    assertEquals(lines.subList(1, 3), afterFirst);
    assertTrue(reviewPeriodAfterOrder.stream().noneMatch(match -> match.getRecordId().equals(orderId)));
  }

  @Test
  void shouldNotExceedLimitWhenMoreMatchesExist() throws Exception {
    for (int i = 0; i < 3; i++) {
      insertOrder(ongoingOrder(ongoing().withReviewDate(date(TARGET))));
    }

    var page = matches(ORDER_REVIEW_DUE, TARGET, FIRST_ID, 2);

    assertEquals(2, page.size());
  }

  private List<CalendarMatch> matches(CalendarIntent intent, String date, String afterId, int limit) throws Exception {
    return await(repository.getMatches(intent, List.of(date), afterId, limit, dbClient));
  }

  private Set<String> toRecordsIds(List<CalendarMatch> matches) {
    var result = new HashSet<String>();
    matches.forEach(match -> result.add(match.getRecordId()));
    return result;
  }

  private CalendarMatch single(List<CalendarMatch> matches, String id) {
    var found = matches.stream().filter(match -> match.getRecordId().equals(id)).toList();
    assertEquals(1, found.size());
    return found.getFirst();
  }

  private Date date(String isoDate) {
    return Date.from(LocalDate.parse(isoDate).atStartOfDay(ZoneOffset.UTC).toInstant());
  }

  private Ongoing ongoing() {
    return new Ongoing().withInterval(123);
  }

  private Ongoing subscription(String renewalDate, Integer reviewPeriod) {
    var ongoing = ongoing().withIsSubscription(true).withReviewPeriod(reviewPeriod);
    return renewalDate == null ? ongoing : ongoing.withRenewalDate(date(renewalDate));
  }

  private PurchaseOrder ongoingOrder(Ongoing ongoing) {
    return ongoingOrder(OPEN, ongoing);
  }

  private PurchaseOrder ongoingOrder(WorkflowStatus workflowStatus, Ongoing ongoing) {
    return order(OrderType.ONGOING, workflowStatus).withOngoing(ongoing);
  }

  private PurchaseOrder oneTimeOrder() {
    return order(OrderType.ONE_TIME, OPEN);
  }

  private PurchaseOrder order(OrderType orderType, WorkflowStatus workflowStatus) {
    return new PurchaseOrder()
      .withId(UUID.randomUUID().toString())
      .withPoNumber("CAL" + NUMBER.incrementAndGet())
      .withOrderType(orderType)
      .withWorkflowStatus(workflowStatus);
  }

  private PoLine line(String orderId, Date subscriptionTo) {
    var details = new Details();
    if (subscriptionTo != null) {
      details.setSubscriptionTo(subscriptionTo);
    }
    return new PoLine()
      .withId(UUID.randomUUID().toString())
      .withPurchaseOrderId(orderId)
      .withPoLineNumber("CAL" + NUMBER.incrementAndGet() + "-1")
      .withTitleOrPackage("Calendar test " + NUMBER.get())
      .withPaymentStatus(PaymentStatus.PENDING)
      .withReceiptStatus(ReceiptStatus.PENDING)
      .withIsPackage(false)
      .withDetails(details);
  }

  private String insertOrder(PurchaseOrder order) throws Exception {
    return insertOrder(order, json -> { });
  }

  private String insertOrder(PurchaseOrder order, Consumer<JsonObject> rawChange) throws Exception {
    return insert(PURCHASE_ORDER_TABLE, order.getId(), toJson(order, rawChange), orderIds);
  }

  private String insertLine(PoLine line) throws Exception {
    return insert(PO_LINE_TABLE, line.getId(), toJson(line, json -> { }), lineIds);
  }

  private JsonObject toJson(Object entity, Consumer<JsonObject> rawChange) throws Exception {
    var json = new JsonObject(ObjectMapperTool.getMapper().writeValueAsString(entity));
    rawChange.accept(json);
    return json;
  }

  private String insert(String table, String id, JsonObject json, Set<String> created) throws Exception {
    await(dbClient.getPgClient().execute("INSERT INTO %s.%s (id, jsonb) VALUES ($1, $2::jsonb)".formatted(SCHEMA, table),
      Tuple.of(UUID.fromString(id), json)));
    created.add(id);
    return id;
  }

  private <T> T await(Future<T> future) throws Exception {
    return future.toCompletionStage().toCompletableFuture().get(30, TimeUnit.SECONDS);
  }

}
