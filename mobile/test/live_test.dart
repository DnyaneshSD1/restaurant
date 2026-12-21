import 'dart:async';

import 'package:flutter_test/flutter_test.dart';
import 'package:platform_mobile/core/live/live_updates.dart';

import 'support/fake_server.dart';

void main() {
  late FakeServer server;
  late List<FakeSocket> sockets;
  late LiveUpdates live;

  setUp(() {
    server = FakeServer()..on('POST /live/tickets', data: ticket);
    sockets = [];
    live = LiveUpdates(server.api('saved'), connect: (uri) => (sockets..add(FakeSocket(uri))).last);
  });
  tearDown(() => live.dispose());

  Future<void> settle() => Future<void>.delayed(const Duration(milliseconds: 10));

  test('waits longer after each failure, but never more than half a minute', () {
    expect([1, 2, 3, 6, 20].map((n) => backoff(n).inMilliseconds), [1000, 2000, 4000, 30000, 30000]);
  });

  test('connects securely with a one-time ticket, and passes messages on', () async {
    final got = <String>[];
    live.messages.listen((m) => got.add('${m.type}:${m.event}:${m.orderId}'));
    live.start();
    await settle();
    expect(sockets.single.uri.toString(), 'wss://api.test/api/v1/live?ticket=t1');
    expect(live.connected, isTrue);
    sockets.single.say({'type': 'order', 'event': 'OrderReady', 'orderId': 'o1'});
    sockets.single.say({'nonsense': true});
    await settle();
    expect(got, ['order:OrderReady:o1', ':null:null']);
  });

  test('reconnects at once when the server asks it to renew, and stays closed after signing out', () async {
    live.start();
    await settle();
    await sockets.first.end(4000);
    await settle();
    expect(sockets, hasLength(2));
    expect(live.connected, isTrue);
    await sockets.last.end(4401);
    await settle();
    expect(live.connected, isFalse);
    await Future<void>.delayed(const Duration(milliseconds: 1200));
    expect(sockets, hasLength(2));
  });

  test('a refused ticket is tried again later, and stopping closes the socket', () async {
    server = FakeServer()
      ..on('POST /live/tickets', status: 503, code: 'UNAVAILABLE', message: 'Down')
      ..on('POST /live/tickets', data: ticket);
    live.dispose();
    live = LiveUpdates(server.api('saved'), connect: (uri) => (sockets..add(FakeSocket(uri))).last);
    live.start();
    await settle();
    expect(sockets, isEmpty);
    await Future<void>.delayed(const Duration(milliseconds: 1100));
    expect(sockets, hasLength(1));
    live.stop();
    expect(sockets.single.closeCode, 1000);
    expect(live.connected, isFalse);
    unawaited(Future<void>.value());
  });
}
