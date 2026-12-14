package org.folio.config;

import java.util.EnumMap;
import java.util.Map;

import io.vertx.core.Vertx;
import org.folio.dao.ExtensionRepository;
import org.folio.dao.PieceClaimingRepository;
import org.folio.dao.PostgresClientFactory;
import org.folio.dao.audit.AuditOutboxEventsLogRepository;
import org.folio.dao.calendar.CalendarMatchPostgresRepository;
import org.folio.dao.calendar.CalendarMatchRepository;
import org.folio.dao.export.ExportHistoryPostgresRepository;
import org.folio.dao.export.ExportHistoryRepository;
import org.folio.dao.lines.PoLinesDAO;
import org.folio.dao.lines.PoLinesPostgresDAO;
import org.folio.dao.order.OrderDAO;
import org.folio.dao.order.OrderPostgresDAO;
import org.folio.event.service.AuditEventProducer;
import org.folio.event.service.AuditOutboxService;
import org.folio.kafka.KafkaConfig;
import org.folio.rest.core.RestClient;
import org.folio.rest.jaxrs.model.CreateInventoryType;
import org.folio.rest.jaxrs.model.OrderLinePatchOperationType;
import org.folio.service.UserService;
import org.folio.services.batch.BatchTrackingService;
import org.folio.services.calendar.CalendarMatchProducer;
import org.folio.services.calendar.CalendarTriggerService;
import org.folio.services.claiming.ClaimSequenceNormalizer;
import org.folio.services.claiming.ClaimSequenceService;
import org.folio.services.claiming.ClaimSequenceValidator;
import org.folio.services.consortium.ConsortiumConfigurationService;
import org.folio.services.inventory.HoldingsService;
import org.folio.services.inventory.InstancesService;
import org.folio.services.inventory.InventoryUpdateService;
import org.folio.services.inventory.OrderLineLocationUpdateService;
import org.folio.services.lines.PoLineNumbersService;
import org.folio.services.lines.PoLinesBatchService;
import org.folio.services.lines.PoLinesService;
import org.folio.services.order.ExportHistoryService;
import org.folio.orders.lines.update.OrderLinePatchOperationService;
import org.folio.orders.lines.update.OrderLinePatchOperationHandlerResolver;
import org.folio.orders.lines.update.OrderLineUpdateInstanceHandler;
import org.folio.orders.lines.update.OrderLineUpdateInstanceStrategy;
import org.folio.orders.lines.update.OrderLineUpdateInstanceStrategyResolver;
import org.folio.orders.lines.update.PatchOperationHandler;
import org.folio.orders.lines.update.instance.WithHoldingOrderLineUpdateInstanceStrategy;
import org.folio.orders.lines.update.instance.WithoutHoldingOrderLineUpdateInstanceStrategy;
import org.folio.services.order.OrderTemplateCategoryService;
import org.folio.services.piece.PieceClaimingService;
import org.folio.services.piece.PieceService;
import org.folio.services.setting.CommonSettingsService;
import org.folio.services.setting.SettingService;
import org.folio.services.title.TitleService;
import org.folio.services.user.NoOpUserService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

@Configuration
@ComponentScan({ "org.folio.verticles", "org.folio.event.listener" })
@Import({ KafkaConfiguration.class, org.folio.spring.ApplicationConfig.class })
public class ApplicationConfig {

  // Override UserService from folio-custom-fields
  @Bean
  public UserService userService(Vertx vertx) {
    return new NoOpUserService(vertx);
  }

  @Bean
  PoLinesDAO poLinesDAO() {
    return new PoLinesPostgresDAO();
  }

  @Bean
  OrderDAO orderDAO() {
    return new OrderPostgresDAO();
  }

  @Bean
  PoLinesService poLinesService(PoLinesDAO poLinesDAO, AuditOutboxService auditOutboxService) {
    return new PoLinesService(poLinesDAO, auditOutboxService);
  }
  @Bean
  PoLinesBatchService poLinesBatchService(AuditOutboxService auditOutboxService, PoLinesService poLinesService) {
    return new PoLinesBatchService(auditOutboxService, poLinesService);
  }

  @Bean
  PieceService pieceService() {
    return new PieceService();
  }

  @Bean
  TitleService titleService() {
    return new TitleService();
  }

  @Bean
  WithHoldingOrderLineUpdateInstanceStrategy withHoldingOrderLineUpdateInstanceStrategy(TitleService titleService, PoLinesService poLinesService, PieceService pieceService) {
    return new WithHoldingOrderLineUpdateInstanceStrategy(titleService, poLinesService, pieceService);
  }

  @Bean
  WithoutHoldingOrderLineUpdateInstanceStrategy withoutHoldingOrderLineUpdateInstanceStrategy(TitleService titleService, PoLinesService poLinesService) {
    return new WithoutHoldingOrderLineUpdateInstanceStrategy(titleService, poLinesService);
  }

  @Bean
  OrderLineUpdateInstanceStrategyResolver orderLineUpdateInstanceStrategyResolver(WithHoldingOrderLineUpdateInstanceStrategy withHoldingOrderLineUpdateInstanceStrategy,
      WithoutHoldingOrderLineUpdateInstanceStrategy withoutHoldingOrderLineUpdateInstanceStrategy) {
    Map<CreateInventoryType, OrderLineUpdateInstanceStrategy> strategies = new EnumMap<>(CreateInventoryType.class);
    strategies.put(CreateInventoryType.INSTANCE_HOLDING_ITEM, withHoldingOrderLineUpdateInstanceStrategy);
    strategies.put(CreateInventoryType.INSTANCE_HOLDING, withHoldingOrderLineUpdateInstanceStrategy);
    strategies.put(CreateInventoryType.INSTANCE, withoutHoldingOrderLineUpdateInstanceStrategy);
    strategies.put(CreateInventoryType.NONE, withoutHoldingOrderLineUpdateInstanceStrategy);
    return new OrderLineUpdateInstanceStrategyResolver(strategies);
  }

  @Bean
  OrderLineUpdateInstanceHandler orderLineUpdateInstanceHandler(OrderLineUpdateInstanceStrategyResolver orderLineUpdateInstanceStrategyResolver) {
    return new OrderLineUpdateInstanceHandler(orderLineUpdateInstanceStrategyResolver);
  }

  @Bean
  OrderLinePatchOperationHandlerResolver operationHandlerResolver(OrderLineUpdateInstanceHandler orderLineUpdateInstanceHandler) {
    Map<OrderLinePatchOperationType, PatchOperationHandler> handlers = new EnumMap<>(OrderLinePatchOperationType.class);
    handlers.put(OrderLinePatchOperationType.REPLACE_INSTANCE_REF, orderLineUpdateInstanceHandler);
    return new OrderLinePatchOperationHandlerResolver(handlers);
  }

  @Bean
  OrderLinePatchOperationService orderLinePatchOperationService (OrderLinePatchOperationHandlerResolver operationHandlerResolver,
      PoLinesService poLinesService, InstancesService instancesService) {
    return new OrderLinePatchOperationService(operationHandlerResolver, poLinesService, instancesService);
  }

  @Bean PoLineNumbersService poLineNumbersService(OrderDAO orderDAO, PoLinesService poLinesService) {
    return new PoLineNumbersService(orderDAO, poLinesService);
  }

  @Bean
  ExportHistoryRepository exportHistoryRepository() {
    return new ExportHistoryPostgresRepository();
  }

  @Bean
  ExportHistoryService exportHistoryService(ExportHistoryRepository exportHistoryRepository) {
    return new ExportHistoryService(exportHistoryRepository);
  }

  @Bean
  AuditEventProducer auditEventProducerService(KafkaConfig kafkaConfig) {
    return new AuditEventProducer(kafkaConfig);
  }

  @Bean
  PostgresClientFactory postgresClientFactory(Vertx vertx) {
    return new PostgresClientFactory(vertx);
  }

  @Bean
  AuditOutboxEventsLogRepository auditOutboxRepository() {
    return new AuditOutboxEventsLogRepository();
  }

  @Bean
  AuditOutboxService auditOutboxService(AuditOutboxEventsLogRepository outboxRepository,
                                        AuditEventProducer producer,
                                        PostgresClientFactory pgClientFactory,
                                        OrderDAO orderDAO,
                                        TitleService titleService) {
    return new AuditOutboxService(outboxRepository, producer, pgClientFactory, orderDAO, titleService);
  }

  @Bean
  ExtensionRepository extensionRepository() {
    return new ExtensionRepository();
  }

  @Bean
  PieceClaimingRepository pieceClaimingRepository() {
    return new PieceClaimingRepository();
  }

  @Bean
  PieceClaimingService pieceClaimingService(PostgresClientFactory pgClientFactory,
                                            ExtensionRepository extensionRepository,
                                            PieceClaimingRepository pieceClaimingRepository,
                                            CommonSettingsService commonSettingsService) {
    return new PieceClaimingService(pgClientFactory, extensionRepository, pieceClaimingRepository, commonSettingsService);
  }

  @Bean
  ConsortiumConfigurationService consortiumConfigurationService(RestClient restClient, SettingService settingService) {
    return new ConsortiumConfigurationService(restClient, settingService);
  }

  @Bean
  InventoryUpdateService inventoryUpdateService(HoldingsService holdingsService, InstancesService instancesService, RestClient restClient) {
    return new InventoryUpdateService(holdingsService, instancesService, restClient);
  }

  @Bean
  HoldingsService holdingsService(RestClient restClient) {
    return new HoldingsService(restClient);
  }

  @Bean
  InstancesService instancesService(RestClient restClient) {
    return new InstancesService(restClient);
  }

  @Bean
  SettingService settingService() {
    return new SettingService();
  }

  @Bean
  CommonSettingsService commonSettingsService(RestClient restClient) {
    return new CommonSettingsService(restClient);
  }

  @Bean
  OrderLineLocationUpdateService orderLineLocationUpdateService(PoLinesService poLinesService, PieceService pieceService) {
    return new OrderLineLocationUpdateService(poLinesService, pieceService);
  }

  @Bean
  OrderTemplateCategoryService orderTemplateCategoryService() {
    return new OrderTemplateCategoryService();
  }

  @Bean
  ClaimSequenceNormalizer claimSequenceNormalizer() {
    return new ClaimSequenceNormalizer();
  }

  @Bean
  ClaimSequenceValidator claimSequenceValidator() {
    return new ClaimSequenceValidator();
  }

  @Bean
  ClaimSequenceService claimSequenceService(ClaimSequenceNormalizer claimSequenceNormalizer,
                                                  ClaimSequenceValidator claimSequenceValidator) {
    return new ClaimSequenceService(claimSequenceNormalizer, claimSequenceValidator);
  }

  @Bean
  BatchTrackingService batchTrackingService() {
    return new BatchTrackingService();
  }

  @Bean
  RestClient restClient() {
    return new RestClient();
  }

  @Bean
  CalendarMatchRepository calendarMatchRepository() {
    return new CalendarMatchPostgresRepository();
  }

  @Bean
  CalendarMatchProducer calendarMatchProducer(KafkaConfig kafkaConfig) {
    return new CalendarMatchProducer(kafkaConfig);
  }

  @Bean
  CalendarTriggerService calendarTriggerService(CalendarMatchRepository calendarMatchRepository,
                                                CalendarMatchProducer calendarMatchProducer,
                                                @Value("${CALENDAR_MATCH_CHUNK_SIZE:500}") int chunkSize) {
    return new CalendarTriggerService(calendarMatchRepository, calendarMatchProducer, chunkSize);
  }
}
