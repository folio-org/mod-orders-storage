package org.folio;

import static org.folio.kafka.KafkaTopicNameHelper.getDefaultNameSpace;
import static org.folio.rest.impl.TestBase.TENANT_HEADER;
import static org.folio.rest.utils.TenantApiTestUtil.deleteTenant;
import static org.folio.rest.utils.TenantApiTestUtil.prepareTenant;

import java.lang.reflect.Field;
import java.net.MalformedURLException;
import java.net.URL;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.folio.dao.calendar.CalendarMatchPostgresRepositoryTest;
import org.folio.dao.lines.PoLinesPostgresDAOTest;
import org.folio.event.KafkaEventUtilTest;
import org.folio.event.handler.CalendarTriggerConsumerTest;
import org.folio.event.handler.EdiExportOrdersHistoryAsyncRecordHandlerTest;
import org.folio.event.handler.HoldingCreateAsyncRecordHandlerTest;
import org.folio.event.handler.HoldingUpdateAsyncRecordHandlerTest;
import org.folio.event.handler.InventoryCreateAsyncRecordHandlerTest;
import org.folio.event.handler.InventoryUpdateAsyncRecordHandlerTest;
import org.folio.event.handler.ItemCreateAsyncRecordHandlerTest;
import org.folio.event.handler.ItemUpdateAsyncRecordHandlerTest;
import org.folio.event.service.AuditOutboxServiceTest;
import org.folio.kafka.KafkaTopicNameHelper;
import org.folio.kafka.services.ModuleIdResolver;
import org.folio.okapi.common.XOkapiHeaders;
import org.folio.orders.lines.update.OrderLineUpdateInstanceHandlerTest;
import org.folio.postgres.testing.PostgresTesterContainer;
import org.folio.rest.RestVerticle;
import org.folio.rest.core.ResponseUtilTest;
import org.folio.rest.core.RestClientTest;
import org.folio.rest.impl.AcquisitionMethodDeprecatedQueryTest;
import org.folio.rest.impl.BatchTrackingAPITest;
import org.folio.rest.impl.ClaimingAPITest;
import org.folio.rest.impl.CustomFieldsAPITest;
import org.folio.rest.impl.CustomFieldsIndexesTest;
import org.folio.rest.impl.EntitiesCrudTest;
import org.folio.rest.impl.EntititesCustomFieldsTest;
import org.folio.rest.impl.HelperUtilsTest;
import org.folio.rest.impl.OrdersAPITest;
import org.folio.rest.impl.PiecesAPITest;
import org.folio.rest.impl.PoLineTransmissionMethodQueryTest;
import org.folio.rest.impl.PoLineBatchAPITest;
import org.folio.rest.impl.PoNumberTest;
import org.folio.rest.impl.PrefixDeprecatedQueryTest;
import org.folio.rest.impl.PurchaseOrderLineNumberTest;
import org.folio.rest.impl.PurchaseOrderLinesApiTest;
import org.folio.rest.impl.PurchaseOrderNumberUniquenessTest;
import org.folio.rest.impl.ReceivingHistoryTest;
import org.folio.rest.impl.SearchOrderLinesTest;
import org.folio.rest.impl.SuffixDeprecatedQueryTest;
import org.folio.rest.impl.TenantReferenceDataTest;
import org.folio.rest.impl.TenantSampleDataTest;
import org.folio.rest.impl.TitleSequenceNumberTest;
import org.folio.rest.impl.WrapperPiecesAPITest;
import org.folio.rest.jaxrs.model.TenantJob;
import org.folio.rest.persist.DBClientTest;
import org.folio.rest.persist.ExceptionUtilTest;
import org.folio.services.calendar.CalendarTriggerServiceTest;
import org.folio.util.AuditUtilsTest;
import org.folio.util.HeaderUtilsTest;
import org.folio.util.InventoryUtilsTest;
import org.folio.rest.persist.PostgresClient;
import org.folio.rest.tools.client.test.HttpClientMock2;
import org.folio.rest.tools.utils.NetworkUtils;
import org.folio.services.consortium.ConsortiumConfigurationServiceTest;
import org.folio.services.inventory.HoldingsServiceTest;
import org.folio.services.inventory.InventoryUpdateServiceTest;
import org.folio.services.lines.PoLIneServiceVertxTest;
import org.folio.services.lines.PoLinesServiceTest;
import org.folio.services.migration.ConfigurationMigrationServiceTest;
import org.folio.services.migration.FiscalYearMigrationServiceTest;
import org.folio.services.piece.PieceServiceTest;
import org.folio.services.setting.CommonSettingsServiceTest;
import org.folio.services.setting.SettingServiceTest;
import org.folio.services.title.TitleServiceTest;
import org.folio.spring.SpringContextUtil;
import org.folio.verticles.MixedVersionConsumersTest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;

import io.restassured.RestAssured;
import io.restassured.http.Header;
import io.vertx.core.AbstractVerticle;
import io.vertx.core.Context;
import io.vertx.core.DeploymentOptions;
import io.vertx.core.ThreadingModel;
import io.vertx.core.Verticle;
import io.vertx.core.Vertx;
import io.vertx.core.impl.VertxImpl;
import io.vertx.core.json.JsonObject;
import lombok.SneakyThrows;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

public class StorageTestSuite {

  private static final Logger log = LogManager.getLogger();

  private static Vertx vertx;
  private static int port = NetworkUtils.nextFreePort();
  public static final Header URL_TO_HEADER = new Header("X-Okapi-Url-to","http://localhost:"+port);
  private static final Header URL_HEADER = new Header(XOkapiHeaders.URL, "http://localhost:" + port);
  private static TenantJob tenantJob;
  private static final DockerImageName KAFKA_IMAGE_NAME = DockerImageName.parse("apache/kafka-native:4.2.0");
  private static final KafkaContainer kafkaContainer = getKafkaContainer();
  public static final String KAFKA_ENV_VALUE = "test-env";
  private static final Duration KAFKA_OBSERVE_TIMEOUT = Duration.ofSeconds(30);
  private static final Duration KAFKA_POLL_INTERVAL = Duration.ofMillis(500);
  private static final String KAFKA_HOST = "KAFKA_HOST";
  private static final String KAFKA_PORT = "KAFKA_PORT";
  private static final String KAFKA_ENV = "ENV";
  private static final String OKAPI_URL_KEY = "OKAPI_URL";
  public static final String MODULE_VERSION = "1.0.0";
  public static final int mockPort = NetworkUtils.nextFreePort();

  private StorageTestSuite() {}

  public static URL storageUrl(String path) throws MalformedURLException {
    return new URL("http", "localhost", port, path);
  }

  public static void initSpringContext(Class<?> defaultConfiguration) {
    SpringContextUtil.init(vertx, getFirstContextFromVertx(vertx), defaultConfiguration);
  }

  public static void clearVertxContext() {
    Context context = getFirstContextFromVertx(vertx);
    context.remove("springContext");
  }

  public static void closeVertx() {
    vertx.close();
  }

  private static Context getFirstContextFromVertx(Vertx vertx) {
    return vertx.deploymentIDs().stream()
      .flatMap(id -> ((VertxImpl)vertx).deploymentManager().deployment(id).deployment().instances().stream())
      .map(Verticle.class::cast)
      .map(StorageTestSuite::getContextWithReflection)
      .filter(Objects::nonNull)
      .findFirst()
      .orElseThrow(() -> new IllegalStateException("Spring context was not created"));
  }

  private static Context getContextWithReflection(Verticle verticle) {
    try {
      Field field = AbstractVerticle.class.getDeclaredField("context");
      field.setAccessible(true);
      return ((Context)field.get(verticle));
    } catch (NoSuchFieldException | IllegalAccessException var2) {
      return null;
    }
  }

  public static void autowireDependencies(Object target) {
    SpringContextUtil.autowireDependenciesFromFirstContext(target, getVertx());
  }

  public static Vertx getVertx() {
    return vertx;
  }

  @BeforeAll
  public static void before() throws InterruptedException, ExecutionException, TimeoutException {

    // tests expect English error messages only, no Danish/German/...
    Locale.setDefault(Locale.US);

    vertx = Vertx.vertx();

    log.info("Start container database");

    PostgresClient.setPostgresTester(new PostgresTesterContainer());

    kafkaContainer.start();
    System.setProperty(KAFKA_HOST, kafkaContainer.getHost());
    System.setProperty(KAFKA_PORT, kafkaContainer.getFirstMappedPort() + "");
    System.setProperty(KAFKA_ENV, KAFKA_ENV_VALUE);
    System.setProperty(OKAPI_URL_KEY, "http://localhost:" + mockPort);
    System.setProperty(ModuleIdResolver.MODULE_VERSION, MODULE_VERSION);

    // Set X-Okapi-Url header for all requests
    RestAssured.requestSpecification = RestAssured.given().header(URL_HEADER);

    DeploymentOptions options = new DeploymentOptions();

    options.setConfig(new JsonObject().put("http.port", port).put(HttpClientMock2.MOCK_MODE, "true"));
    options.setThreadingModel(ThreadingModel.WORKER);

    startVerticle(options);

    tenantJob = prepareTenant(TENANT_HEADER, false, false);
  }

  @AfterAll
  public static void after() throws InterruptedException, ExecutionException, TimeoutException {
    log.info("Delete tenant");
    deleteTenant(tenantJob, TENANT_HEADER);

    CompletableFuture<String> undeploymentComplete = new CompletableFuture<>();

    vertx.close().onComplete(ar -> {
      if (ar.succeeded()) {
        undeploymentComplete.complete(null);
      } else {
        undeploymentComplete.completeExceptionally(ar.cause());
      }
    });

    undeploymentComplete.get(20, TimeUnit.SECONDS);
    kafkaContainer.stop();
    log.info("Stop database");
    PostgresClient.stopPostgresTester();
  }

  private static void startVerticle(DeploymentOptions options)
    throws InterruptedException, ExecutionException, TimeoutException {

    log.info("Start verticle");

    CompletableFuture<String> deploymentComplete = new CompletableFuture<>();

    vertx.deployVerticle(RestVerticle.class.getName(), options).onComplete(ar -> {
      if (ar.succeeded()) {
        deploymentComplete.complete(ar.result());
      } else {
        deploymentComplete.completeExceptionally(ar.cause());
      }
    });

    deploymentComplete.get(60, TimeUnit.SECONDS);
  }

  @SneakyThrows
  public static List<String> checkKafkaEventSent(String tenant, String eventType, int expected, String userId) {
    String topicToObserve = formatToKafkaTopicName(tenant, eventType);
    return observeTopic(topicToObserve, expected, userId);
  }

  private static List<String> observeTopic(String topic, int expected, String userId) {
    List<String> result = new ArrayList<>();
    long deadline = System.nanoTime() + KAFKA_OBSERVE_TIMEOUT.toNanos();
    try (var kafkaConsumer = createKafkaConsumer()) {
      kafkaConsumer.subscribe(List.of(topic));
      if (expected <= 0) {
        collectUserRecords(kafkaConsumer.poll(KAFKA_OBSERVE_TIMEOUT), userId, result);
        return result;
      }
      long remaining;
      while (result.size() < expected && (remaining = deadline - System.nanoTime()) > 0) {
        var pollTimeout = Duration.ofNanos(Math.min(remaining, KAFKA_POLL_INTERVAL.toNanos()));
        collectUserRecords(kafkaConsumer.poll(pollTimeout), userId, result);
      }
    }
    return result;
  }

  private static void collectUserRecords(ConsumerRecords<String, String> records, String userId, List<String> result) {
    records.forEach(rec -> {
      var header = rec.headers().lastHeader(RestVerticle.OKAPI_USERID_HEADER.toLowerCase());
      if (header != null && new String(header.value()).equalsIgnoreCase(userId)) {
        result.add(rec.value());
      }
    });
  }

  @SneakyThrows
  public static List<String> checkKafkaEventSent(String tenant, String eventType, Duration pollTimeout) {
    var obtainedRecords = new ArrayList<String>();
    try (var kafkaConsumer = createKafkaConsumer()) {
      kafkaConsumer.subscribe(List.of(formatToKafkaTopicName(tenant, eventType)));
      kafkaConsumer.poll(pollTimeout).forEach(rec -> obtainedRecords.add(rec.value()));
    }
    return obtainedRecords;
  }

  private static KafkaConsumer<String, String> createKafkaConsumer() {
    Properties consumerProperties = new Properties();
    consumerProperties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafkaContainer.getBootstrapServers());
    consumerProperties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
    consumerProperties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
    consumerProperties.put(ConsumerConfig.GROUP_ID_CONFIG, "test-group");
    consumerProperties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
    return new KafkaConsumer<>(consumerProperties);
  }

  @SneakyThrows
  public static void sendKafkaRecord(String topic, String key, String value, Map<String, String> headers) {
    var producerRecord = new ProducerRecord<>(topic, key, value);
    headers.forEach((name, headerValue) -> producerRecord.headers().add(name, headerValue.getBytes()));
    try (var kafkaProducer = createKafkaProducer()) {
      kafkaProducer.send(producerRecord).get(30, TimeUnit.SECONDS);
    }
  }

  private static KafkaProducer<String, String> createKafkaProducer() {
    Properties producerProperties = new Properties();
    producerProperties.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, kafkaContainer.getBootstrapServers());
    producerProperties.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
    producerProperties.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
    return new KafkaProducer<>(producerProperties);
  }

  private static KafkaContainer getKafkaContainer() {
    return new KafkaContainer(KAFKA_IMAGE_NAME)
      .withStartupAttempts(3);
  }

  private static String formatToKafkaTopicName(String tenant, String eventType) {
    return KafkaTopicNameHelper.formatTopicName(KAFKA_ENV_VALUE, getDefaultNameSpace(), tenant, eventType);
  }

  @Nested
  class EntitiesCrudTestNested extends EntitiesCrudTest {}
  @Nested
  class OrdersAPITestNested extends OrdersAPITest {}
  @Nested
  class PiecesAPITestNested extends PiecesAPITest {}
  @Nested
  class PoNumberTestNested extends PoNumberTest {}
  @Nested
  class PurchaseOrderLineApiTest extends PurchaseOrderLinesApiTest {}
  @Nested
  class PurchaseOrderLineNumberTestNested extends PurchaseOrderLineNumberTest {}
  @Nested
  class PurchaseOrderNumberUniquenessTestNested extends PurchaseOrderNumberUniquenessTest {}
  @Nested
  class ReceivingHistoryTestNested extends ReceivingHistoryTest {}
  @Nested
  class TitleSequenceNumberTestNested extends TitleSequenceNumberTest {}
  @Nested
  class SearchOrderLinesTestNested extends SearchOrderLinesTest {}
  @Nested
  class TenantRefereceDataTestNested extends TenantReferenceDataTest {}
  @Nested
  class TenantSampleDataTestNested extends TenantSampleDataTest {}
  @Nested
  class HelperUtilsTestNested extends HelperUtilsTest {}
  @Nested
  class PoLinesServiceTestNested extends PoLinesServiceTest {}
  @Nested
  class PoLinesPostgresDAOTestNested extends PoLinesPostgresDAOTest {}
  @Nested
  class DBClientTestNested extends DBClientTest {}
  @Nested
  class ExceptionUtilTestNested extends ExceptionUtilTest {}
  @Nested
  class AuditUtilsTestNested extends AuditUtilsTest {}
  @Nested
  class ResponseUtilTestNested extends ResponseUtilTest {}
  @Nested
  class EdiExportOrdersHistoryAsyncRecordHandlerTestNested extends EdiExportOrdersHistoryAsyncRecordHandlerTest {}
  @Nested
  class InventoryCreateAsyncRecordHandlerTestNested extends InventoryCreateAsyncRecordHandlerTest {}
  @Nested
  class InventoryUpdateAsyncRecordHandlerTestNested extends InventoryUpdateAsyncRecordHandlerTest {}
  @Nested
  class ItemCreateAsyncRecordHandlerTestNested extends ItemCreateAsyncRecordHandlerTest {}
  @Nested
  class HoldingCreateAsyncRecordHandlerTestNested extends HoldingCreateAsyncRecordHandlerTest {}
  @Nested
  class HoldingUpdateAsyncRecordHandlerTestNested extends HoldingUpdateAsyncRecordHandlerTest {}
  @Nested
  class ItemUpdateAsyncRecordHandlerTestNested extends ItemUpdateAsyncRecordHandlerTest {}
  @Nested
  class AuditOutboxServiceTestNested extends AuditOutboxServiceTest {}
  @Nested
  class KafkaEventUtilTestNested extends KafkaEventUtilTest {}
  @Nested
  class PieceServiceTestNested extends PieceServiceTest {}
  @Nested
  class TitleServiceTestNested extends TitleServiceTest {}
  @Nested
  class OrderLineUpdateInstanceHandlerTestNested extends OrderLineUpdateInstanceHandlerTest {}
  @Nested
  class PoLIneServiceVertxTestNested extends PoLIneServiceVertxTest {}
  @Nested
  class PoLineBatchAPITestNested extends PoLineBatchAPITest {}
  @Nested
  class ClaimingAPITestNested extends ClaimingAPITest {}
  @Nested
  class CustomFieldsAPITestNested extends CustomFieldsAPITest {}
  @Nested
  class CustomFieldsIndexesTestNested extends CustomFieldsIndexesTest {}
  @Nested
  class EntititesCustomFieldsTestNested extends EntititesCustomFieldsTest {}
  @Nested
  class ConsortiumConfigurationServiceTestNested extends ConsortiumConfigurationServiceTest {}
  @Nested
  class InventoryUpdateServiceTestNested extends InventoryUpdateServiceTest {}
  @Nested
  class HoldingsServiceTestNested extends HoldingsServiceTest {}
  @Nested
  class RestClientTestNested extends RestClientTest {}
  @Nested
  class WrapperPiecesAPITestNested extends WrapperPiecesAPITest {}
  @Nested
  class BatchTrackingAPITestNested extends BatchTrackingAPITest {}
  @Nested
  class ConfigurationMigrationServiceTestNested extends ConfigurationMigrationServiceTest {}
  @Nested
  class FiscalYearMigrationServiceTestNested extends FiscalYearMigrationServiceTest {}

  @Nested
  class PrefixDeprecatedQueryTestNested extends PrefixDeprecatedQueryTest {}

  @Nested
  class SuffixDeprecatedQueryTestNested extends SuffixDeprecatedQueryTest {}

  @Nested
  class AcquisitionMethodDeprecatedQueryTestNested extends AcquisitionMethodDeprecatedQueryTest {}

  @Nested
  class PoLineTransmissionMethodQueryTestNested extends PoLineTransmissionMethodQueryTest {}

  @Nested
  class CalendarTriggerServiceTestNested extends CalendarTriggerServiceTest {}

  @Nested
  class CalendarMatchPostgresRepositoryTestNested extends CalendarMatchPostgresRepositoryTest {}

  @Nested
  class CalendarTriggerConsumerTestNested extends CalendarTriggerConsumerTest {}

  @Nested
  class MixedVersionConsumersTestNested extends MixedVersionConsumersTest {}

  @Nested
  class CommonSettingsServiceTestNested extends CommonSettingsServiceTest {}

  @Nested
  class SettingServiceTestNested extends SettingServiceTest {}

  @Nested
  class HeaderUtilsTestNested extends HeaderUtilsTest {}

  @Nested
  class InventoryUtilsTestNested extends InventoryUtilsTest {}
}
