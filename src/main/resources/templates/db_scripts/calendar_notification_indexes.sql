-- Support the calendar trigger queries, which match the date part (YYYY-MM-DD) of the stored values
CREATE INDEX IF NOT EXISTS purchase_order_ongoing_review_date
  ON ${myuniversity}_${mymodule}.purchase_order (left(jsonb->'ongoing'->>'reviewDate', 10));

CREATE INDEX IF NOT EXISTS purchase_order_ongoing_renewal_date
  ON ${myuniversity}_${mymodule}.purchase_order (left(jsonb->'ongoing'->>'renewalDate', 10));

CREATE INDEX IF NOT EXISTS po_line_details_subscription_to
  ON ${myuniversity}_${mymodule}.po_line (left(jsonb->'details'->>'subscriptionTo', 10));
