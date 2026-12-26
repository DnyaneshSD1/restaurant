-- Phase 10: figures for monitoring that span every restaurant. Counts and ages only: no restaurant, order or person.
CREATE FUNCTION platform_health() RETURNS TABLE (
  outbox_waiting bigint, outbox_oldest_seconds bigint, webhooks_stuck bigint, notifications_failed_hour bigint,
  provider_tasks_stuck bigint, rollup_lag_seconds bigint, forecast_ok_hours bigint, forecast_last_failed boolean)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public, pg_temp AS $$
  SELECT (SELECT count(*) FROM outbox_event WHERE published_at IS NULL),
         (SELECT coalesce(extract(epoch FROM now() - min(created_at))::bigint, 0) FROM outbox_event WHERE published_at IS NULL),
         (SELECT count(*) FROM webhook_event WHERE processed_at IS NULL AND received_at < now() - interval '5 minutes'),
         (SELECT count(*) FROM notification WHERE status = 'FAILED' AND created_at > now() - interval '1 hour'),
         (SELECT count(*) FROM provider_task WHERE done_at IS NULL AND created_at < now() - interval '15 minutes'),
         (SELECT CASE WHEN read_until = '-infinity' THEN -1 ELSE extract(epoch FROM now() - read_until)::bigint END FROM rollup_state),
         (SELECT coalesce(extract(epoch FROM now() - max(finished_at))::bigint / 3600, -1) FROM forecast_run WHERE outcome = 'OK'),
         (SELECT coalesce((SELECT outcome = 'FAILED' FROM forecast_run ORDER BY started_at DESC LIMIT 1), false)) $$;
REVOKE EXECUTE ON FUNCTION platform_health FROM PUBLIC;
GRANT EXECUTE ON FUNCTION platform_health TO app_user;
