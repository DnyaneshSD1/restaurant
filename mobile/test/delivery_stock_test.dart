import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:platform_mobile/app.dart';
import 'package:platform_mobile/core/api/api_client.dart';
import 'package:platform_mobile/core/live/live_updates.dart' as live;
import 'package:platform_mobile/core/session/session.dart';
import 'package:platform_mobile/features/work/deliveries_screen.dart' as deliveries;
import 'package:platform_mobile/features/work/models.dart';

import 'support/fake_server.dart';

Json aDelivery({String status = 'READY', int cash = 21900, List<String> next = const ['OUT_FOR_DELIVERY']}) => {
  'id': 'o1',
  'orderId': 'o1',
  'number': '261221-4',
  'status': status,
  'zone': 'Near',
  'customerName': 'Asha Rao',
  'phone': '+919876500001',
  'address': {'name': 'Asha Rao', 'phone': '+919876500001', 'line1': '4 Lake View Road', 'line2': 'Flat 2', 'city': 'Bengaluru', 'pinCode': '560038'},
  'landmark': 'Near the temple',
  'items': [
    {'name': 'Dal', 'quantity': 2},
  ],
  'total': 21900,
  'cashToCollect': cash,
  'version': 4,
  'allowedNext': next,
};

void main() {
  late FakeServer server;
  late List<Uri> opened;
  setUp(() {
    opened = [];
    deliveries.openLink = (uri) async {
      opened.add(uri);
      return true;
    };
    live.liveConnect = (uri) => FakeSocket(uri);
    server = FakeServer()
      ..on('POST /auth/refresh', data: signedIn(job('Spice House', 'Delivery', screen: 'DELIVERY')))
      ..on('GET /branches', data: [branch])
      ..on('GET /orders', data: <Json>[])
      ..on('GET /me/notifications', data: <Json>[])
      ..on('POST /live/tickets', status: 503, code: 'UNAVAILABLE', message: 'Not in this test');
  });

  Future<void> open(WidgetTester tester, List<String> can) async {
    server.on('GET /me', data: profile(can: can));
    final session = server.session(AppKind.staff, 'saved');
    await tester.pumpWidget(PlatformApp(session: session));
    await session.resume();
    await tester.pumpAndSettle();
    addTearDown(() async => tester.pumpWidget(const SizedBox()));
  }

  Future<void> tap(WidgetTester tester, Object what) async {
    await tester.tap(what is Finder ? what : find.text(what as String));
    await tester.pumpAndSettle();
  }

  test('amounts read the way a cook says them', () {
    expect([amount(1250, 'g'), amount(500, 'ml'), amount(1, 'pc'), amount(-1500, 'ml'), amount(0.5, 'g')], ['1.25 kg', '500 ml', '1 piece', '-1.5 l', '0.5 g']);
  });

  testWidgets('a rider sees where to go and what to collect, calls the guest and marks it picked up', (tester) async {
    var current = aDelivery();
    server
      ..onData('GET /deliveries/mine', () => [current])
      ..onData('POST /orders/o1/transitions', () {
        current = aDelivery(status: 'OUT_FOR_DELIVERY', next: const ['DELIVERED']);
        return <String, Object?>{};
      });
    await open(tester, const ['order.view', 'delivery.perform']);
    expect(find.text('261221-4 · Near'), findsOneWidget);
    expect(find.text('4 Lake View Road, Flat 2'), findsOneWidget);
    expect(find.text('Landmark: Near the temple'), findsOneWidget);
    expect(find.text('Collect ₹219.00'), findsOneWidget);
    await tap(tester, 'Call');
    await tap(tester, 'Map');
    expect(opened.map((u) => u.toString()), ['tel:+919876500001', contains('query=4+Lake+View+Road%2C+Flat+2%2C+Bengaluru+560038')]);
    await tap(tester, 'Picked up');
    expect(jsonDecode(server.calls.lastWhere((c) => c.url.path.endsWith('/transitions')).body), {'to': 'OUT_FOR_DELIVERY', 'version': 4});
    expect(find.text('Delivered'), findsOneWidget);
    expect(find.text('Tables'), findsNothing);
  });

  testWidgets('with nothing assigned the rider is told what to expect', (tester) async {
    server.on('GET /deliveries/mine', data: <Json>[]);
    await open(tester, const ['order.view', 'delivery.perform']);
    expect(find.textContaining('Nothing to deliver right now'), findsOneWidget);
  });

  testWidgets('a manager records waste from the store room, with a reason and a key', (tester) async {
    server
      ..on('GET /tables', data: [tableOne])
      ..on(
        'GET /branches/b1/stock',
        data: [
          {'ingredientId': 'p', 'name': 'Paneer', 'unit': 'g', 'quantity': 1250, 'reorderLevel': 2000, 'value': 40000, 'low': true},
          {'ingredientId': 'o', 'name': 'Oil', 'unit': 'ml', 'quantity': -50, 'value': 0, 'low': false},
        ],
      )
      ..on('POST /stock-movements', status: 201, data: <String, Object?>{});
    await open(tester, const ['table.view', 'order.view', 'inventory.view', 'inventory.adjust']);
    await tap(tester, 'Stock');
    expect(find.text('Worth ₹400.00 at cost'), findsOneWidget);
    expect(find.text('1.25 kg'), findsOneWidget);
    expect(find.text('-50 ml'), findsOneWidget);
    expect(find.textContaining('Low', findRichText: true), findsOneWidget);
    await tap(tester, find.textContaining('Paneer', findRichText: true));
    await tester.enterText(find.widgetWithText(TextField, 'How much'), '0.2');
    await tester.pumpAndSettle();
    await tap(tester, find.byType(DropdownButton<String>));
    await tap(tester, find.text('kg').last);
    expect(tester.widget<FilledButton>(find.widgetWithText(FilledButton, 'Save')).onPressed, isNull);
    await tester.enterText(find.widgetWithText(TextField, 'Reason'), 'Spoiled');
    await tester.pumpAndSettle();
    await tap(tester, 'Save');
    final sent = server.calls.lastWhere((c) => c.url.path.endsWith('/stock-movements'));
    expect(jsonDecode(sent.body), {'branchId': 'b1', 'ingredientId': 'p', 'kind': 'WASTE', 'unit': 'kg', 'reason': 'Spoiled', 'quantity': 0.2});
    expect(sent.headers['Idempotency-Key'], hasLength(32));
  });
}
