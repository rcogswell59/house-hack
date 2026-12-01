-- Event collaboration: the analyzer publishes alert events, the notifier consumes them.
-- One event per (profile, listing, kind), so re-analysing a listing never re-alerts.
create unique index alert_events_once on alert_events (profile_id, listing_id, kind);
-- The notifier's queue: events not yet delivered, oldest first.
create index alert_events_pending on alert_events (id) where delivered_at is null;
