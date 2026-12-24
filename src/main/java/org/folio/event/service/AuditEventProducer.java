package org.folio.event.service;

import static org.folio.util.AuditUtils.buildTopicName;
import static org.folio.util.AuditUtils.getMetadataOrThrow;
import static org.folio.util.AuditUtils.convertToSnapshot;
import static org.folio.util.AuditUtils.copyCreatedMetadata;

import java.util.Date;
import java.util.Map;
import java.util.Optional;

import org.folio.event.AuditEventType;
import org.folio.event.dto.AuditEntityWrapper;
import org.folio.kafka.KafkaConfig;
import org.folio.kafka.SimpleKafkaProducerManager;
import org.folio.kafka.services.KafkaProducerRecordBuilder;
import org.folio.rest.jaxrs.model.OrderAuditEvent;
import org.folio.rest.jaxrs.model.OrderLineAuditEvent;
import org.folio.rest.jaxrs.model.OrderLineSnapshot;
import org.folio.rest.jaxrs.model.OrderSnapshot;
import org.folio.rest.jaxrs.model.OutboxEventLog.EntityType;
import org.folio.rest.jaxrs.model.Piece;
import org.folio.rest.jaxrs.model.PieceAuditEvent;
import org.folio.rest.jaxrs.model.PieceSnapshot;
import org.folio.rest.jaxrs.model.PoLine;
import org.folio.rest.jaxrs.model.PurchaseOrder;
import org.folio.rest.jaxrs.model.Title;
import org.folio.rest.jaxrs.model.TitleSnapshot;
import org.folio.rest.tools.utils.TenantTool;

import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.kafka.client.producer.KafkaProducer;
import io.vertx.kafka.client.producer.KafkaProducerRecord;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;

@RequiredArgsConstructor
@Log4j2
public class AuditEventProducer {

  private final KafkaConfig kafkaConfig;

  /**
   * Sends event for order change(Create, Edit, Delete) to kafka.
   * OrderId is used as partition key to send all events for particular order to the same partition.
   *
   * @param eventId      the event id, the same on every re-send of the outbox row
   * @param order        the event payload
   * @param eventAction  the event action
   * @param okapiHeaders the okapi headers
   * @return future with true if sending was success or failed future in another case
   */
  public Future<Boolean> sendOrderEvent(String eventId,
                                        AuditEntityWrapper<PurchaseOrder, Void> orderWrapper,
                                        OrderAuditEvent.Action eventAction,
                                        Map<String, String> okapiHeaders) {
    var order = orderWrapper.entity();
    var event = getOrderEvent(eventId, order, orderWrapper.originalEntity(), eventAction);
    log.info("Starting to send event with id: {} for Order to Kafka for orderId: {}", event.getId(), order.getId());
    return sendToKafka(AuditEventType.ACQ_ORDER_CHANGED, event, okapiHeaders, event.getOrderId(), EntityType.ORDER)
      .onFailure(t -> log.warn("sendOrderEvent failed, order id={}", order.getId(), t));
  }

  /**
   * Sends change event for order line to kafka.
   * OrderLineId is used as partition key to send all events for particular order to the same partition.
   *
   * @param eventId      the event id, the same on every re-send of the outbox row
   * @param poLine       the event payload
   * @param eventAction  the event action
   * @param okapiHeaders the okapi headers
   * @return future with true if sending was success or failed future otherwise
   */
  public Future<Boolean> sendOrderLineEvent(String eventId,
                                            AuditEntityWrapper<PoLine, PurchaseOrder> poLineWrapper,
                                            OrderLineAuditEvent.Action eventAction,
                                            Map<String, String> okapiHeaders) {
    var poLine = poLineWrapper.entity();
    var event = getOrderLineEvent(eventId, poLine, poLineWrapper.originalEntity(), poLineWrapper.parentEntity(), eventAction);
    log.info("Starting to send event with id: {} for Order Line to Kafka for orderLineId: {}", event.getId(), poLine.getId());
    return sendToKafka(AuditEventType.ACQ_ORDER_LINE_CHANGED, event, okapiHeaders, event.getOrderLineId(), EntityType.ORDER_LINE)
      .onFailure(t -> log.warn("sendOrderLineEvent failed, poLine id={}", poLine.getId(), t));
  }

  /**
   * Sends change event for piece to kafka.
   * PieceId is used as partition key to send all events for particular piece to the same partition.
   *
   * @param eventId      the event id, the same on every re-send of the outbox row
   * @param piece        the event payload
   * @param eventAction  the event action
   * @param okapiHeaders the okapi headers
   * @return future with true if sending was success or failed future otherwise
   */
  public Future<Boolean> sendPieceEvent(String eventId,
                                        AuditEntityWrapper<Piece, Title> pieceWrapper,
                                        PieceAuditEvent.Action eventAction,
                                        Map<String, String> okapiHeaders) {
    var piece = pieceWrapper.entity();
    var event = getPieceEvent(eventId, piece, pieceWrapper.originalEntity(), pieceWrapper.parentEntity(), eventAction);
    log.info("Starting to send event with id: {} for Piece to Kafka for pieceId: {}", event.getId(), piece.getId());
    return sendToKafka(AuditEventType.ACQ_PIECE_CHANGED, event, okapiHeaders, event.getPieceId(), EntityType.PIECE)
      .onFailure(t -> log.warn("sendPieceEvent failed, piece id={}", piece.getId(), t));
  }

  private OrderAuditEvent getOrderEvent(String eventId, @Nonnull PurchaseOrder order, @Nullable PurchaseOrder originalOrder, OrderAuditEvent.Action eventAction) {
    var metadata = getMetadataOrThrow(order::getMetadata, order::getId);
    var originalSnapshot = convertToSnapshot(originalOrder, OrderSnapshot.class);
    var snapshot = convertToSnapshot(order, OrderSnapshot.class);
    Optional.ofNullable(snapshot).map(OrderSnapshot::getMetadata)
      .ifPresent(snapshotMetadata -> copyCreatedMetadata(Optional.ofNullable(originalSnapshot).map(OrderSnapshot::getMetadata).orElse(null), snapshotMetadata));
    return new OrderAuditEvent()
      .withId(eventId)
      .withAction(eventAction)
      .withOrderId(order.getId())
      .withEventDate(new Date())
      .withActionDate(metadata.getUpdatedDate())
      .withUserId(metadata.getUpdatedByUserId())
      .withOriginalOrderSnapshot(originalSnapshot)
      .withOrderSnapshot(snapshot);
  }

  OrderLineAuditEvent getOrderLineEvent(String eventId, @Nonnull PoLine poLine, @Nullable PoLine originalPoLine,
                                        @Nullable PurchaseOrder order, OrderLineAuditEvent.Action eventAction) {
    var metadata = getMetadataOrThrow(poLine::getMetadata, poLine::getId);
    var originalSnapshot = convertToSnapshot(originalPoLine, OrderLineSnapshot.class);
    var snapshot = convertToSnapshot(poLine, OrderLineSnapshot.class);
    Optional.ofNullable(snapshot).map(OrderLineSnapshot::getMetadata)
      .ifPresent(snapshotMetadata -> copyCreatedMetadata(Optional.ofNullable(originalSnapshot).map(OrderLineSnapshot::getMetadata).orElse(null), snapshotMetadata));
    return new OrderLineAuditEvent()
      .withId(eventId)
      .withAction(eventAction)
      .withOrderId(poLine.getPurchaseOrderId())
      .withOrderLineId(poLine.getId())
      .withEventDate(new Date())
      .withActionDate(metadata.getUpdatedDate())
      .withUserId(metadata.getUpdatedByUserId())
      .withOriginalOrderLineSnapshot(originalSnapshot)
      .withOrderLineSnapshot(snapshot)
      .withOrderSnapshot(convertToSnapshot(order, OrderSnapshot.class));
  }

  PieceAuditEvent getPieceEvent(String eventId, @Nonnull Piece piece, @Nullable Piece originalPiece,
                                @Nullable Title title, PieceAuditEvent.Action eventAction) {
    var metadata = getMetadataOrThrow(piece::getMetadata, piece::getId);
    var originalSnapshot = convertToSnapshot(originalPiece, PieceSnapshot.class);
    var snapshot = convertToSnapshot(piece, PieceSnapshot.class);
    Optional.ofNullable(snapshot).map(PieceSnapshot::getMetadata)
      .ifPresent(snapshotMetadata -> copyCreatedMetadata(Optional.ofNullable(originalSnapshot).map(PieceSnapshot::getMetadata).orElse(null), snapshotMetadata));
    return new PieceAuditEvent()
      .withId(eventId)
      .withAction(eventAction)
      .withPieceId(piece.getId())
      .withEventDate(new Date())
      .withActionDate(metadata.getUpdatedDate())
      .withUserId(metadata.getUpdatedByUserId())
      .withOriginalPieceSnapshot(originalSnapshot)
      .withPieceSnapshot(snapshot)
      .withTitleSnapshot(convertToSnapshot(title, TitleSnapshot.class));
  }

  private Future<Boolean> sendToKafka(AuditEventType eventType,
                                      Object eventPayload,
                                      Map<String, String> okapiHeaders,
                                      String key,
                                      EntityType entityType) {
    String tenantId = TenantTool.tenantId(okapiHeaders);
    String topicName = buildTopicName(kafkaConfig.getEnvId(), tenantId, eventType.getTopicName());
    KafkaProducerRecord<String, String> kafkaProducerRecord = new KafkaProducerRecordBuilder<String, Object>(tenantId)
      .key(key)
      .value(eventPayload)
      .topic(topicName)
      .propagateOkapiHeaders(okapiHeaders)
      .build();

    SimpleKafkaProducerManager producerManager = new SimpleKafkaProducerManager(Vertx.currentContext().owner(), kafkaConfig);
    KafkaProducer<String, String> producer = producerManager.createShared(topicName);
    return producer.send(kafkaProducerRecord)
      .map(event -> true)
      .onComplete(reply -> {
        producer.end().onComplete(ear -> producer.close());
        if (reply.succeeded()) {
          log.info("Event with type '{}' for {} id: '{}' was sent to kafka topic '{}'", eventType, entityType, key, topicName);
        } else {
          log.error("Producer write error for event '{}' for {} id: '{}' for kafka topic '{}'", eventType, entityType, key, topicName, reply.cause());
        }
      });
  }

}
