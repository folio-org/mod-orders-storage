# mod-orders-storage

Copyright (C) 2018-2023 The Open Library Foundation

This software is distributed under the terms of the Apache License,
Version 2.0. See the file "[LICENSE](LICENSE)" for more information.

## Introduction

This is the Orders storage module.

*NOTE*: This module is intended for internal use only.  Please use the APIs provided by mod-orders instead.  There is a lot of business logic in mod-orders that will be bypassed if talking directly to the storage layer. While this is mainly important for create/update/delete operations, it also includes get operations as well. For instance, summary information is calculated in the business logic module (mod-orders).

## Preparation

### Sample Data Loading

Sample data can be optionally loaded during tenant initialization. By default, if no parameters are passed the sample data will not be loaded. 

The module supports v1.2 of the Okapi _tenant interface. This version of the interface allows Okapi to pass tenant initialization parameters using the tenantParameters key. Currently, the only parameter supported is the loadSample key, which will cause the module to load sample data for the tenant if set to true. Here is an example of passing the parameter to the module via Okapi's /_/proxy/tenants/<tenantId>/install endpoint:

* ENABLING VIA OKAPI:
curl -w '\n' -X POST -d '[ { "id": "mod-orders-storage-3.0.0", "action": "enable" } ]' http://localhost:9130/_/proxy/tenants/test-tenant/install?tenantParameters=loadSample=true
This results in a post to the module's _tenant API with the following structure:
```
{
  "module_to": "mod-orders-storage-3.3.0",
  "parameters": [
    {
      "key": "loadSample",
      "value": "true"
    }
  ]
}
```

* STANDALONE:
A post to http://localhost:8081/_/tenant
```
{
	"module_to": "mod-orders-storage-3.0.0-SNAPSHOT",
	"parameters": [
    {
      "key": "loadSample",
      "value": "true"
    }
    ]
}
```
DATA SOURCE

The sample data lives in /resources/data folder. Each folder is named identical to the endpoint the data has to be loaded to. The TenantReferenceAPI will then be able to load data into the corresponding table using a POST to the endpoint


### Modifying default sample data loading behavior
Sample data load behavior can be modified by passing a command line argument loadSample
Unlike the tenant parameters the command Line argument will be applicable for all the tenants.

* COMMAND LINE: 
java -jar target/mod-orders-storage-fat.jar loadSample=true


Note: The priority for the parameters in the order Tenant Parameters > Command Line argument > Default value

### Search and Filtering on APIs
In order to support search and filtering for the APIs /orders-storage/purchase-orders and /orders-storage/po-lines was implemented [cross index approach](https://github.com/folio-org/raml-module-builder#cql2pgjson-foreign-key-cross-table-index-queries)


## Additional information

### Kafka domain event pattern
The pattern means that every time when a domain entity is created/updated/deleted a message is posted to kafka topic. 
Currently, domain events are supported for orders, order lines and pieces The events are posted into the following topics:

- `ACQ_ORDER_CHANGED` - for orders
- `ACQ_ORDER_LINE_CHANGED` - for order lines
- `ACQ_PIECE_CHANGED` - for pieces

The event payload has the following structure:
```json5
{
  "id": "12bb13f6-d0fa-41b5-b0ad-d6561975121b",
  "action": "CREATED|UPDATED|DELETED",
  "userId": "1d4f3f6-d0fa-41b5-b0ad-d6561975121b",
  "eventDate": "2024-11-14T10:00:00.000+0000",
  "actionDate": "2024-11-14T10:00:00.000+0000",
  "entitySnapshot": { } // entity being either: order, orderLine, piece
}
```

Default value for all partitions is 1.
Kafka partition key for all the events is entity id.

### Calendar-based notifications
The module consumes `NOTIFICATION_CALENDAR_TRIGGER` events (only the ones with the header
`x-folio-target-module: mod-orders-storage`), finds the orders and order lines (regardless of their statuses) whose dates
equal one of the event's target dates, and publishes them to `NOTIFICATION_CALENDAR_MATCH`, one event per page of matches.

| Intent                  | Entity type  | Matched when                                                                                                            |
|-------------------------|--------------|-------------------------------------------------------------------------------------------------------------------------|
| `OrderReviewDue`        | `order`      | ongoing order, `ongoing.isSubscription` is not true, `ongoing.reviewDate` is a target date                              |
| `OrderRenewalDue`       | `order`      | ongoing order, `ongoing.isSubscription` is true, `ongoing.renewalDate` is a target date                                 |
| `OrderReviewPeriodOpen` | `order`      | ongoing order, `ongoing.isSubscription` is true, `reviewPeriod` > 0, `renewalDate - reviewPeriod` days is a target date |
| `POLSubscriptionEnding` | `order-line` | `details.subscriptionTo` is a target date, any order line                                                               |

| Name                      | Default value | Description                                                                          |
|---------------------------|---------------|--------------------------------------------------------------------------------------|
| CALENDAR_MATCH_CHUNK_SIZE | 500           | Number of matches (orders or order lines) in one `NOTIFICATION_CALENDAR_MATCH` event |

### Kafka consumers in a mixed-version deployment
Several versions of the module can run in one cluster, each serving its own tenants. The consumer groups contain the exact
module id (`mod-orders-storage-<MODULE_VERSION>`), so every version receives all events, and with the tenant filter enabled it
processes only the events of the tenants entitled to it. The events must have the `x-okapi-tenant` or `folio.tenantId` header.

| Consumer | Consumer group |
|---|---|
| EDI export history, calendar trigger, inventory item create, inventory holding create | `<event type>.<module id>` |
| Inventory item update, inventory holding update | `<event type>.<module id>_<verticle name>`: they read the same topics as the create consumers and need their own groups |

A new module version starts with new consumer groups. All consumers use `earliest`, so a new group also reads the events
that are still retained in the topics.

| Environment variable | Default value | Description |
|---|---|---|
| `MODULE_VERSION` | Version from `pom.xml` | Exact module version including the CI build number. Must exactly match the `MODULE_VERSION` of the associated sidecar. The default has no build number, so the variable is required when the tenant filter is enabled: the module does not start without it. |
| `OKAPI_URL` | `http://okapi:9130` | URL of the sidecar container, used to look up the entitled tenants. |
| `KAFKA_TENANT_FILTER_ENABLED` | `false` | Set to `true` to enable tenant-aware Kafka filtering. |
| `KAFKA_TENANT_FILTER_TENANT_DISABLED_STRATEGY` | `SKIP` | Strategy applied when a message's tenant is not entitled to this module version. Supported values: `ACCEPT`, `SKIP`, `FAIL`. |
| `KAFKA_TENANT_FILTER_ALL_TENANTS_DISABLED_STRATEGY` | `FAIL` | Strategy applied when no tenants are entitled to this module version. Must be set to `SKIP` in mixed-version environments. |
| `KAFKA_TENANT_FILTER_ENTITLEMENT_REFRESH_INTERVAL_SECONDS` | `900` | Interval, in seconds, for refreshing the entitlement cache from the sidecar. |
| `KAFKA_TENANT_FILTER_ENTITLEMENT_LOOKUP_TIMEOUT_SECONDS` | `5` | Timeout, in seconds, for an entitlement lookup request to the sidecar. |

### Issue tracker

See project [MODORDSTOR](https://issues.folio.org/browse/MODORDSTOR)
at the [FOLIO issue tracker](https://dev.folio.org/guidelines/issue-tracker).

### Other documentation

Other [modules](https://dev.folio.org/source-code/#server-side) are described,
with further FOLIO Developer documentation at
[dev.folio.org](https://dev.folio.org/)
