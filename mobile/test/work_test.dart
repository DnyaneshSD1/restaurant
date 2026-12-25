import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:material_ui/material_ui.dart';
import 'package:platform_mobile/app.dart';
import 'package:platform_mobile/core/api/api_client.dart';
import 'package:platform_mobile/core/money.dart';
import 'package:platform_mobile/core/session/session.dart';
import 'package:platform_mobile/features/work/models.dart' show Order;

import 'support/fake_server.dart';

const quote = {'subtotal': 18000, 'discount': 0, 'tax': 900, 'delivery': 0, 'total': 18900, 'unavailable': <String>[]};
final tikka = dish(
  'Tikka',
  price: 14000,
  variants: [
    {'id': 'half', 'name': 'Half', 'price': 14000},
    {'id': 'full', 'name': 'Full', 'price': 24000},
  ],
  groups: [
    {
      'id': 'g',
      'name': 'Bread',
      'minChoices': 1,
      'maxChoices': 1,
      'addons': [
        {'id': 'naan', 'name': 'Naan', 'price': 4000, 'available': true},
        {'id': 'roti', 'name': 'Roti', 'price': 0, 'available': false},
      ],
    },
  ],
);

void main() {
  late FakeServer server;
  setUp(
    () => server = FakeServer()
      ..on('POST /auth/refresh', data: signedIn(job('Spice House', 'Waiter')))
      ..on('GET /branches', data: [branch])
      ..on('GET /tables', data: [tableOne])
      ..on('GET /branches/b1/menu', data: menu([dish('Dal'), tikka, dish('Fish', available: false)]))
      ..on('POST /orders/quote', data: quote)
      ..on('GET /me/notifications', data: <Json>[])
      ..on('POST /live/tickets', status: 503, code: 'UNAVAILABLE', message: 'Not in this test'),
  );

  Future<void> open(WidgetTester tester, {List<String>? can, List<Json> orders = const []}) async {
    server.on('GET /me', data: can == null ? profile() : profile(can: can));
    if (!server.answers('GET /orders')) server.on('GET /orders', data: orders);
    final session = server.session(AppKind.staff, 'saved');
    await tester.pumpWidget(PlatformApp(session: session));
    await session.resume();
    await tester.pumpAndSettle();
    addTearDown(() async => tester.pumpWidget(const SizedBox())); // stops the timers
  }

  Future<void> tap(WidgetTester tester, Object what) async {
    await tester.tap(what is Finder ? what : find.text(what as String));
    await tester.pumpAndSettle();
  }

  List<http.Request> sent(String path) => [
    for (final c in server.calls)
      if (c.method == 'POST' && c.url.path.endsWith(path)) c,
  ];
  bool enabled(WidgetTester tester, String label) => tester.widget<FilledButton>(find.widgetWithText(FilledButton, label)).onPressed != null;

  test('money uses Indian grouping', () {
    expect([0, 5, 29400, 12500050, 1234567890].map(formatMoney), ['₹0.00', '₹0.05', '₹294.00', '₹1,25,000.50', '₹1,23,45,678.90']);
  });

  testWidgets('a waiter takes an order at a table, and the server sets the price', (tester) async {
    server.on('POST /orders', status: 201, data: anOrder());
    await open(tester);
    expect(find.text('Free, 4 seats'), findsOneWidget);
    await tap(tester, 'T1');
    await tap(tester, 'New order');
    await tap(tester, 'Dal');
    await tap(tester, 'Dal');
    await tap(tester, 'Fish'); // sold out, so nothing happens
    await tap(tester, 'Tikka');
    expect(find.text('Roti (sold out)'), findsOneWidget);
    expect(enabled(tester, 'Choose: Bread'), isFalse);
    await tap(tester, 'Full');
    await tap(tester, 'Naan');
    await tap(tester, 'Add for ₹280.00');
    await tap(tester, 'Review 3 items');
    expect(find.text('₹189.00'), findsOneWidget);
    await tap(tester, find.text('Add note').first);
    await tester.enterText(find.byType(TextField), 'Less spicy');
    await tap(tester, 'Save');
    await tap(tester, 'Send to the kitchen');

    final request = sent('/orders').single;
    expect(request.headers['Idempotency-Key'], matches(r'^[0-9a-f]{32}$'));
    expect(server.bodyOf(server.calls.indexOf(request)), {
      'branchId': 'b1',
      'fulfilment': 'DINE_IN',
      'tableId': 't1',
      'lines': [
        {'menuItemId': 'dal', 'addonIds': <Object?>[], 'quantity': 2, 'instructions': 'Less spicy'},
        {
          'menuItemId': 'tikka',
          'variantId': 'full',
          'addonIds': ['naan'],
          'quantity': 1,
        },
      ],
    });
    expect(find.text('Tables'), findsOneWidget); // back where the waiter started
  });

  testWidgets('a lost answer is sent again with the same key, a refusal with a new one', (tester) async {
    server
      ..onCall('POST /orders', (_) => throw http.ClientException('lost'))
      ..on(
        'POST /orders',
        status: 422,
        code: 'VALIDATION_FAILED',
        message: 'Something in your order has just sold out. Please review it.',
        fields: [
          {'field': 'lines', 'message': 'Sold out'},
        ],
      )
      ..on('POST /orders', status: 201, data: anOrder());
    await open(tester);
    await tap(tester, 'Takeaway order');
    await tap(tester, 'Dal');
    await tap(tester, 'Review 1 item');
    await tap(tester, 'Send to the kitchen');
    expect(find.textContaining('could not reach the server'), findsOneWidget);
    await tap(tester, 'Send to the kitchen');
    expect(find.textContaining('just sold out'), findsOneWidget);
    await tap(tester, 'Send to the kitchen');
    final keys = [for (final r in sent('/orders')) r.headers['Idempotency-Key']];
    expect(keys, hasLength(3));
    expect(keys[0], keys[1]);
    expect(keys[2], isNot(keys[1]));
    expect(server.bodyOf(server.calls.indexOf(sent('/orders').last))['fulfilment'], 'TAKEAWAY');
  });

  testWidgets('a sold-out dish is named and holds the order back', (tester) async {
    server.on(
      'POST /orders/quote',
      data: {
        ...quote,
        'unavailable': ['dal'],
      },
    ); // answers queue, so the first quote is fine
    await open(tester);
    await tap(tester, 'Takeaway order');
    await tap(tester, 'Dal');
    await tap(tester, 'Review 1 item');
    expect(enabled(tester, 'Send to the kitchen'), isTrue);
    await tap(tester, find.byTooltip('One more Dal'));
    expect(find.text('Sold out. Remove it to continue.'), findsOneWidget);
    expect(enabled(tester, 'Send to the kitchen'), isFalse);
    await tap(tester, find.byTooltip('One less Dal'));
    await tap(tester, find.byTooltip('One less Dal'));
    expect(find.text('Review 1 item'), findsNothing); // an empty cart closes itself
  });

  testWidgets('orders show only the moves the server allows', (tester) async {
    final waiting = [
      anOrder(status: 'READY', version: 4, next: ['COMPLETED']),
    ];
    server.onCall('POST /orders/o1/transitions', (_) {
      waiting.clear();
      return http.Response('{"success":true,"message":"OK","data":null}', 200);
    });
    server.onCall('GET /orders', (_) => http.Response.bytes(utf8.encode(jsonEncode({'success': true, 'message': 'OK', 'data': waiting})), 200));
    await open(tester);
    expect(find.text('Food ready, 4 seats'), findsOneWidget);
    await tap(tester, 'Orders');
    expect(find.text('Table T1'), findsOneWidget);
    expect(find.textContaining('Less spicy'), findsOneWidget);
    expect(find.text('Add items'), findsNothing);
    await tap(tester, 'Complete');
    expect(server.bodyOf(server.calls.indexOf(sent('/transitions').single)), {'to': 'COMPLETED', 'version': 4});
    expect(find.textContaining('No open orders'), findsOneWidget);
  });

  testWidgets('an order from a delivery app is called by the app and its order ID', (tester) async {
    await open(
      tester,
      orders: [
        {...anOrder(status: 'CONFIRMED'), 'tableLabel': null, 'fulfilment': 'TAKEAWAY', 'source': 'ZOMATO', 'externalRef': 'ZOM-5521', 'collectedBy': 'Zomato rider'},
        {...anOrder(id: 'o2', status: 'CONFIRMED'), 'tableLabel': null, 'fulfilment': 'TAKEAWAY', 'source': 'OTHER_PARTNER', 'externalRef': 'MP-1', 'collectedBy': 'magicpin rider'},
      ],
    );
    await tap(tester, 'Orders');
    expect(find.text('Zomato ZOM-5521'), findsOneWidget);
    expect(find.text('magicpin MP-1'), findsOneWidget);
    expect(Order.from({...anOrder(), 'tableLabel': null}).place, 'Takeaway');
    expect(Order.from(anOrder()).fromApp, isFalse);
  });

  testWidgets('cancelling needs a reason, and a conflict is explained', (tester) async {
    server.on('POST /orders/o1/transitions', status: 409, code: 'CONFLICT', message: 'This order has changed. Check it and try again.');
    await open(tester, orders: [anOrder()]);
    await tap(tester, 'Orders');
    await tap(tester, 'Cancel');
    expect(enabled(tester, 'Cancel order'), isFalse);
    await tester.enterText(find.byType(TextField), 'Guest left');
    await tester.pumpAndSettle();
    await tap(tester, 'Cancel order');
    expect(server.bodyOf(server.calls.indexOf(sent('/transitions').single)), {'to': 'CANCELLED', 'version': 1, 'reason': 'Guest left'});
    expect(find.textContaining('has changed'), findsOneWidget);
  });

  testWidgets('extra items join the order with its version', (tester) async {
    server.on('POST /orders/o1/lines', status: 201, data: anOrder(version: 2));
    await open(tester, orders: [anOrder()]);
    await tap(tester, 'Orders');
    await tap(tester, 'Add items');
    expect(find.text('Add to Table T1'), findsOneWidget);
    await tap(tester, 'Dal');
    await tap(tester, 'Review 1 item');
    await tap(tester, 'Send to the kitchen');
    expect(server.bodyOf(server.calls.indexOf(sent('/lines').single)), {
      'version': 1,
      'lines': [
        {'menuItemId': 'dal', 'addonIds': <Object?>[], 'quantity': 1},
      ],
    });
  });

  testWidgets('a chef sees orders but no tables and no way to take an order', (tester) async {
    await open(
      tester,
      can: ['menu.view', 'order.view', 'kitchen.advance'],
      orders: [
        anOrder(next: ['ACCEPTED', 'REJECTED']),
      ],
    );
    expect(find.text('Accept'), findsOneWidget);
    expect(find.text('Takeaway order'), findsNothing);
    expect(find.text('Tables'), findsNothing);
    expect(server.paths, isNot(contains('/tables')));
  });

  testWidgets('guests leaving is recorded, or refused while orders are open', (tester) async {
    server
      ..on(
        'GET /tables',
        data: [
          {...tableOne, 'openSessionId': 's1'},
        ],
      )
      ..on('POST /tables/t1/clear', status: 409, code: 'CONFLICT', message: 'This table still has open orders. Complete or cancel them first.');
    await open(tester);
    await tester.pump(const Duration(seconds: 5)); // the next round brings the seated table
    await tester.pumpAndSettle();
    expect(find.text('Seated, 4 seats'), findsOneWidget);
    await tap(tester, 'T1');
    await tap(tester, 'Guests have left');
    expect(find.textContaining('still has open orders'), findsOneWidget);
  });

  testWidgets('a lost connection keeps the last orders on screen and says so', (tester) async {
    await open(tester, orders: [anOrder()]);
    await tap(tester, 'Orders');
    server.down = true;
    await tester.pump(const Duration(seconds: 5));
    await tester.pumpAndSettle();
    expect(find.text('No connection. This may be out of date.'), findsOneWidget);
    expect(find.text('Table T1'), findsOneWidget);
    server.down = false;
    await tester.pump(const Duration(seconds: 5));
    await tester.pumpAndSettle();
    expect(find.textContaining('No connection'), findsNothing);
  });

  testWidgets('everything fits a small phone with large text, and has names for screen readers', (tester) async {
    tester.view
      ..physicalSize = const Size(320, 640)
      ..devicePixelRatio = 1;
    tester.platformDispatcher.textScaleFactorTestValue = 1.6;
    addTearDown(() {
      tester.view.reset();
      tester.platformDispatcher.clearTextScaleFactorTestValue();
    });
    await open(
      tester,
      orders: [
        anOrder(next: ['ACCEPTED', 'CANCELLED', 'REJECTED']),
      ],
    );
    await expectLater(tester, meetsGuideline(androidTapTargetGuideline));
    await expectLater(tester, meetsGuideline(labeledTapTargetGuideline));
    await tap(tester, 'Orders');
    await expectLater(tester, meetsGuideline(labeledTapTargetGuideline));
    await tap(tester, 'Takeaway order');
    await tap(tester, 'Tikka');
    await tap(tester, 'Naan');
    await tap(tester, 'Add for ₹180.00');
    await tap(tester, 'Review 1 item');
    await expectLater(tester, meetsGuideline(labeledTapTargetGuideline));
    expect(tester.takeException(), isNull);
  });

  testWidgets('with no open branch there is nothing to do yet', (tester) async {
    server.on(
      'GET /branches',
      data: [
        {...branch, 'status': 'DRAFT'},
      ],
    );
    server.on('GET /me', data: profile());
    final api = server.api('saved');
    await api.get('/branches'); // uses up the first answer
    final session = Session(app: AppKind.staff, api: api);
    await tester.pumpWidget(PlatformApp(session: session));
    await session.resume();
    await tester.pumpAndSettle();
    expect(find.text('None of your branches is open.'), findsOneWidget);
  });
}
