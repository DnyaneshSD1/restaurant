#!/bin/sh
# Auto-creation is off, so a typo in a topic name fails instead of making a new topic.
set -eu
for t in tenant.events subscription.events menu.events order.events billing.events payment.events inventory.events delivery.events integration.events notification.commands; do
  /opt/kafka/bin/kafka-topics.sh --bootstrap-server "$KAFKA" --create --if-not-exists --topic "$t" --partitions 6 --replication-factor 1
  /opt/kafka/bin/kafka-topics.sh --bootstrap-server "$KAFKA" --create --if-not-exists --topic "$t.dead" --partitions 1 --replication-factor 1
done
