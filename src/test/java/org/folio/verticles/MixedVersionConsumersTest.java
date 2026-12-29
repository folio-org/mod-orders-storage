package org.folio.verticles;

import static org.folio.StorageTestSuite.KAFKA_ENV_VALUE;
import static org.folio.StorageTestSuite.MODULE_VERSION;
import static org.folio.StorageTestSuite.getVertx;
import static org.folio.StorageTestSuite.sendKafkaRecord;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.GroupListing;
import org.folio.kafka.KafkaConfig;
import org.folio.kafka.KafkaTopicNameHelper;
import org.folio.kafka.filtering.TenantEntitlementFilterProperties;
import org.folio.kafka.services.ModuleIdResolver;
import org.folio.okapi.common.XOkapiHeaders;
import org.folio.rest.impl.InitAPIs;
import org.folio.rest.impl.TestBase;
import org.folio.rest.tools.utils.ModuleName;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.GenericApplicationContext;

import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.http.HttpServer;
import io.vertx.core.json.JsonArray;

public class MixedVersionConsumersTest extends TestBase {

  private static final String MODULE_NAME = "mod-orders-storage";
  private static final String EVENT_TYPE = "MIXED_VERSION_TEST";
  private static final String TOPIC = KAFKA_ENV_VALUE + ".Default.ALL." + EVENT_TYPE;
  private static final long TIMEOUT_MS = 60_000;

  @Test
  void shouldUseModuleIdInConsumerGroupsAndNotShareGroupBetweenConsumersOfSameTopic() throws Exception {
    var moduleId = MODULE_NAME + "-" + MODULE_VERSION;
    var expected = Set.of(
      "inventory.item." + moduleId,
      "inventory.item." + moduleId + "_InventoryItemUpdateConsumersVerticle",
      "inventory.holdings-record." + moduleId,
      "inventory.holdings-record." + moduleId + "_InventoryHoldingUpdateConsumersVerticle",
      "edi-export-history.create." + moduleId,
      "NOTIFICATION_CALENDAR_TRIGGER." + moduleId);

    assertEquals(new TreeSet<>(expected), new TreeSet<>(awaitModuleGroups(moduleId, expected.size())));
  }

  @Test
  void shouldUseVersionFromPomWhenModuleVersionIsNotSet() throws Exception {
    var verticle = new RecordingVerticle();
    System.clearProperty(ModuleIdResolver.MODULE_VERSION);
    try {
      await(getVertx().deployVerticle(verticle));

      var moduleId = MODULE_NAME + "-" + ModuleName.getModuleVersion();
      assertEquals(Set.of(EVENT_TYPE + "." + moduleId), awaitModuleGroups(moduleId, 1));
    } finally {
      System.setProperty(ModuleIdResolver.MODULE_VERSION, MODULE_VERSION);
      undeploy(verticle);
    }
  }

  @Test
  void shouldNotStartModuleWhenTenantFilterIsEnabledWithoutModuleVersion() {
    System.setProperty(TenantEntitlementFilterProperties.ENABLED, "true");
    System.clearProperty(ModuleIdResolver.MODULE_VERSION);
    try {
      Promise<Boolean> started = Promise.promise();
      new InitAPIs().init(getVertx(), getVertx().getOrCreateContext(), started::handle);

      var failure = assertThrows(ExecutionException.class, () -> await(started.future()));
      assertInstanceOf(IllegalStateException.class, failure.getCause());
    } finally {
      System.clearProperty(TenantEntitlementFilterProperties.ENABLED);
      System.setProperty(ModuleIdResolver.MODULE_VERSION, MODULE_VERSION);
    }
  }

  @Test
  void shouldProcessOnlyEventsOfTenantsEntitledToModuleVersion() throws Exception {
    var sidecar = startSidecar(Map.of(MODULE_NAME + "-2.0.0", "tenant2", MODULE_NAME + "-3.0.0", "tenant3"));
    var version2 = new RecordingVerticle();
    var version3 = new RecordingVerticle();
    try {
      deploy(version2, "2.0.0", sidecar.actualPort());
      deploy(version3, "3.0.0", sidecar.actualPort());

      sendEvent("tenant3", "event1");
      sendEvent("tenant2", "event2");
      sendEvent("tenant3", "event3");
      sendEvent("tenant2", "event4");

      assertEquals(Set.of("event2", "event4"), version2.awaitEvents(2));
      assertEquals(Set.of("event1", "event3"), version3.awaitEvents(2));
    } finally {
      undeploy(version2);
      undeploy(version3);
      await(sidecar.close());
    }
  }

  private static Set<String> awaitModuleGroups(String moduleId, int expectedCount) throws Exception {
    var properties = new Properties();
    properties.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG,
      System.getProperty("KAFKA_HOST") + ":" + System.getProperty("KAFKA_PORT"));
    var deadline = System.currentTimeMillis() + TIMEOUT_MS;
    try (var admin = Admin.create(properties)) {
      Set<String> groups;
      do {
        TimeUnit.MILLISECONDS.sleep(200);
        groups = admin.listGroups().all().get(30, TimeUnit.SECONDS).stream()
          .map(GroupListing::groupId)
          .filter(group -> group.contains(moduleId))
          .collect(Collectors.toSet());
      } while (groups.size() < expectedCount && System.currentTimeMillis() < deadline);
      return groups;
    }
  }

  private static HttpServer startSidecar(Map<String, String> tenantByModuleId) throws Exception {
    return await(getVertx().createHttpServer()
      .requestHandler(request -> {
        var moduleId = request.path().replace("/entitlements/modules/", "");
        request.response().end(JsonArray.of(tenantByModuleId.get(moduleId)).encode());
      })
      .listen(0));
  }

  private static void deploy(RecordingVerticle verticle, String moduleVersion, int sidecarPort) throws Exception {
    var okapiUrl = System.getProperty(TenantEntitlementFilterProperties.OKAPI_URL);
    System.setProperty(TenantEntitlementFilterProperties.ENABLED, "true");
    System.setProperty(TenantEntitlementFilterProperties.OKAPI_URL, "http://localhost:" + sidecarPort);
    System.setProperty(ModuleIdResolver.MODULE_VERSION, moduleVersion);
    try {
      await(getVertx().deployVerticle(verticle));
    } finally {
      System.clearProperty(TenantEntitlementFilterProperties.ENABLED);
      System.setProperty(TenantEntitlementFilterProperties.OKAPI_URL, okapiUrl);
      System.setProperty(ModuleIdResolver.MODULE_VERSION, MODULE_VERSION);
    }
  }

  private static void undeploy(RecordingVerticle verticle) throws Exception {
    if (verticle.deploymentID() != null) {
      await(getVertx().undeploy(verticle.deploymentID()));
    }
  }

  private static void sendEvent(String tenant, String value) {
    sendKafkaRecord(TOPIC, "key", value, Map.of(XOkapiHeaders.TENANT, tenant));
  }

  private static <T> T await(Future<T> future) throws Exception {
    return future.toCompletionStage().toCompletableFuture().get(30, TimeUnit.SECONDS);
  }

  private static class RecordingVerticle extends AbstractConsumersVerticle<String> {

    private final BlockingQueue<String> events = new LinkedBlockingQueue<>();

    RecordingVerticle() {
      super(KafkaConfig.builder()
        .envId(KAFKA_ENV_VALUE)
        .kafkaHost(System.getProperty("KAFKA_HOST"))
        .kafkaPort(System.getProperty("KAFKA_PORT"))
        .build(), new GenericApplicationContext());
      loadLimit = 5;
    }

    @Override
    protected Future<Void> createConsumers() {
      var subscriptionDefinition = KafkaTopicNameHelper.createSubscriptionDefinition(
        kafkaConfig.getEnvId(), KafkaTopicNameHelper.getDefaultNameSpace(), EVENT_TYPE);
      return createConsumer(EVENT_TYPE, subscriptionDefinition, kafkaRecord -> {
        events.add(kafkaRecord.value());
        return Future.succeededFuture(kafkaRecord.key());
      }).mapEmpty();
    }

    Set<String> awaitEvents(int expectedCount) throws InterruptedException {
      var received = new HashSet<String>();
      for (var n = 0; n < expectedCount; n++) {
        received.addAll(poll(TIMEOUT_MS));
      }
      received.addAll(poll(2_000));
      return received;
    }

    private List<String> poll(long timeoutMs) throws InterruptedException {
      var event = events.poll(timeoutMs, TimeUnit.MILLISECONDS);
      return event == null ? List.of() : List.of(event);
    }
  }
}
