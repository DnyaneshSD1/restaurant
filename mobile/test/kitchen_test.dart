import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:material_ui/material_ui.dart';
import 'package:platform_mobile/app.dart';
import 'package:platform_mobile/core/api/api_client.dart';
import 'package:platform_mobile/core/live/live_updates.dart' as live;
import 'package:platform_mobile/core/session/session.dart';

import 'support/fake_server.dart';

Json aTicket({
  String id = 'o1',
  String status = 'CONFIRMED',
  List<String> next = const ['ACCEPTED', 'REJECTED'],
  int priority = 0,
  String prep = 'WAITING',
  Duration ago = const Duration(minutes: 3),
}) => {
  'orderId': id,
  'number': 'A-41',
  'place': 'Table 7',
  'fulfilment': 'DINE_IN',
  'status': status,
  'priority': priority,
  'version': 2,
  'allowedNext': next,
  'placedAt': DateTime.now().subtract(ago).toUtc().toIso8601String(),
  'lines': [
    {'id': 'l1', 'name': 'Dosa', 'quantity': 2, 'unitPrice': 9000, 'lineTotal': 18000, 'choices': <String>[], 'instructions': 'No onion', 'prep': prep},
  ],
};

void main() {
  late FakeServer server;
  late List<FakeSocket> sockets;
  setUp(() {
    sockets = [];
    live.liveConnect = (uri) => (sockets..add(FakeSocket(uri))).last;
    server = FakeServer()
      ..on('POST /auth/refresh', data: signedIn(job('Spice House', 'Chef', screen: 'KITCHEN')))
      ..on('GET /branches', data: [branch])
      ..on('GET /tables', data: [tableOne])
      ..on('GET /orders', data: <Json>[])
      ..on('GET /me/notifications', data: <Json>[])
      ..on('POST /live/tickets', data: ticket);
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

  List<http.Request> sent(String path) => [
    for (final c in server.calls)
      if (c.method == 'POST' && c.url.path.endsWith(path)) c,
  ];
  int asked(String path) => server.calls.where((c) => c.method == 'GET' && c.url.path.endsWith(path)).length;
  const chef = ['menu.view', 'order.view', 'kitchen.view', 'kitchen.advance'];

  testWidgets('the cook accepts an order and moves it dish by dish', (tester) async {
    var now = aTicket(priority: 1, ago: const Duration(minutes: 25));
    server
      ..onData('GET /kitchen/tickets', () => [now])
      ..onData('POST /orders/o1/transitions', () {
        now = aTicket(status: 'ACCEPTED', next: ['PREPARING']);
        return <String, Object?>{};
      })
      ..onData('POST /kitchen/lines/l1/prep', () {
        now = aTicket(status: 'PREPARING', next: ['READY'], prep: 'PREPARING');
        return <String, Object?>{};
      });
    await open(tester, chef);
    expect(find.text('Table 7'), findsOneWidget);
    expect(find.text('No onion'), findsOneWidget);
    expect(find.textContaining('Rush', findRichText: true), findsOneWidget);
    expect(find.textContaining('25 min (late)', findRichText: true), findsOneWidget);
    expect(find.text('Tables'), findsNothing); // a chef has no tables
    await tap(tester, 'Accept');
    expect(jsonDecode(sent('/transitions').single.body), {'to': 'ACCEPTED', 'version': 2});
    await tap(tester, '2 × Dosa');
    expect(jsonDecode(sent('/prep').single.body), {'prep': 'PREPARING'});
    expect(find.text('Cooking'), findsOneWidget);
    expect(find.text('Order ready'), findsOneWidget);
  });

  testWidgets('rejecting asks why first', (tester) async {
    server
      ..on('GET /kitchen/tickets', data: [aTicket()])
      ..on('POST /orders/o1/transitions', data: <String, Object?>{});
    await open(tester, chef);
    await tap(tester, 'Reject');
    await tester.enterText(find.byType(TextField), 'Out of batter');
    await tester.pumpAndSettle();
    await tap(tester, 'Reject order');
    expect(jsonDecode(sent('/transitions').single.body), {'to': 'REJECTED', 'version': 2, 'reason': 'Out of batter'});
  });

  testWidgets('a live message brings the new ticket without waiting', (tester) async {
    var tickets = <Json>[];
    server.onData('GET /kitchen/tickets', () => tickets);
    await open(tester, chef);
    expect(find.textContaining('No orders for the kitchen'), findsOneWidget);
    final before = asked('/kitchen/tickets');
    tickets = [aTicket()];
    sockets.single.say({'type': 'order', 'event': 'OrderConfirmed', 'orderId': 'o1'});
    await tester.pumpAndSettle();
    expect(asked('/kitchen/tickets'), before + 1);
    expect(find.text('Table 7'), findsOneWidget);
    sockets.single.say({'type': 'notice', 'title': 'x'});
    await tester.pumpAndSettle();
    expect(asked('/kitchen/tickets'), before + 1); // a notice is not a kitchen change
  });

  testWidgets('a waiter asks for the bill, sees their own tables first and finds a dish', (tester) async {
    server
      ..on(
        'GET /tables',
        data: [
          tableOne,
          {...tableOne, 'id': 't2', 'label': 'T2', 'mine': true, 'billRequestedAt': '2026-12-20T10:00:00Z'},
        ],
      )
      ..on(
        'GET /orders',
        data: [anOrder(status: 'READY', next: const [])],
      )
      ..on('GET /branches/b1/menu', data: menu([dish('Dal'), dish('Fish', available: false)]))
      ..on('POST /orders/o1/bill-request', data: null);
    await open(tester, const ['menu.view', 'table.view', 'order.view', 'order.create', 'order.advance', 'bill.request']);
    expect(find.text('T2 · Yours'), findsOneWidget);
    expect(find.textContaining('Wants bill'), findsOneWidget);
    expect(find.text('Ready to serve: Table T1'), findsOneWidget);
    expect(tester.getTopLeft(find.text('T2 · Yours')).dx, lessThan(tester.getTopLeft(find.text('T1')).dx));
    await tap(tester, 'T1');
    await tap(tester, 'Ask the till for the bill');
    expect(sent('/bill-request'), hasLength(1));
    expect(find.text('The till has been told.'), findsOneWidget);
    await tap(tester, 'Menu');
    await tester.enterText(find.byType(TextField), 'fi');
    await tester.pumpAndSettle();
    expect(find.text('Not available now'), findsOneWidget);
    await tester.enterText(find.byType(TextField), 'pizza');
    await tester.pumpAndSettle();
    expect(find.text('No dish matches “pizza”.'), findsOneWidget);
  });

  testWidgets('the bell counts unread notices and clears them', (tester) async {
    final unread = {'id': 'n1', 'kind': 'order.ready', 'title': 'Order ready', 'body': 'Table T1: order 7 is ready to serve', 'createdAt': '2026-12-20T10:00:00Z'};
    server
      ..on('GET /me/notifications', data: [unread])
      ..on('POST /me/notifications/read-all', data: null);
    await open(tester, const ['menu.view', 'table.view', 'order.view']);
    expect(find.byTooltip('Notifications, 1 unread'), findsOneWidget);
    await tap(tester, find.byTooltip('Notifications, 1 unread'));
    expect(find.text('Table T1: order 7 is ready to serve', findRichText: true), findsNothing);
    expect(find.textContaining('ready to serve'), findsOneWidget);
    server.on('GET /me/notifications', data: <Json>[]);
    await tap(tester, 'Mark all as read');
    expect(sent('/read-all'), hasLength(1));
    await tester.pageBack();
    await tester.pumpAndSettle();
    expect(find.byTooltip('Notifications, none unread'), findsOneWidget);
  });
}
