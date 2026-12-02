-- Support the calendar trigger queries, which match the date part (YYYY-MM-DD) of the stored values
CREATE INDEX IF NOT EXISTS purchase_order_ongoing_review_date
  ON ${myuniversity}_${mymodule}.purchase_order (left(jsonb->'ongoing'->>'reviewDate', 10));

CREATE INDEX IF NOT EXISTS purchase_order_ongoing_renewal_date
  ON ${myuniversity}_${mymodule}.purchase_order (left(jsonb->'ongoing'->>'renewalDate', 10));

CREATE INDEX IF NOT EXISTS po_line_details_subscription_to
  ON ${myuniversity}_${mymodule}.po_line (left(jsonb->'details'->>'subscriptionTo', 10));

-- The review period start (renewalDate minus reviewPeriod days) is computed per order, so only the candidate orders are
-- indexed. The regular expressions keep the index free of casts that could fail on malformed values.
-- The predicate must be kept in sync with the OrderReviewPeriodOpen query in CalendarMatchPostgresRepository.
CREATE INDEX IF NOT EXISTS purchase_order_review_period_open
  ON ${myuniversity}_${mymodule}.purchase_order (id)
  WHERE jsonb->>'orderType' = 'Ongoing'
    AND jsonb->'ongoing'->>'isSubscription' = 'true'
    AND jsonb->'ongoing'->>'reviewPeriod' ~ '^[1-9][0-9]{0,4}$'
    AND jsonb->'ongoing'->>'renewalDate' ~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}';
