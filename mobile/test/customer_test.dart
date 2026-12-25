import 'dart:async';

import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:platform_mobile/app.dart';
import 'package:platform_mobile/core/api/api_client.dart';
import 'package:platform_mobile/core/open_link.dart' as links;
import 'package:platform_mobile/core/session/session.dart';
import 'package:platform_mobile/features/customer/customer_home.dart' as home;
import 'package:platform_mobile/features/customer/links.dart';

import 'support/fake_server.dart';

Json tracking({String status = 'CONFIRMED', int paid = 0, int due = 18900, bool canPay = false, bool canCancel = false, bool canReview = false, Json? review}) => {
  'id': 'o1',
  'number': '261225-4',
  'status': status,
  'fulfilment': 'TAKEAWAY',
  'restaurantName': 'Spice House',
  'slug': 'spice',
  'branchName': 'Indiranagar',
  'createdAt': '2026-12-25T06:00:00Z',
  'steps': [
    {'status': 'CREATED', 'at': '2026-12-25T06:00:00Z'},
  ],
  'lines': [
    {'name': 'Dal', 'quantity': 1, 'total': 18900},
  ],
  'total': 18900,
  'paid': paid,
  'due': due,
  'canPayOnline': canPay,
  'canCancel': canCancel,
  'canReview': canReview,
  'version': 2,
  'review': ?review,
};
const quote = {'subtotal': 18000, 'discount': 0, 'tax': 900, 'delivery': 0, 'total': 18900, 'unavailable': <String>[]};
const page = {
  'slug': 'spice',
  'name': 'Spice House',
  'cuisines': ['North Indian'],
  'rating': 4.5,
  'ratingCount': 2,
  'payOnline': true,
  'branches': [
    {'id': 'b1', 'name': 'Indiranagar', 'line1': '12 MG Road', 'city': 'Bengaluru', 'pinCode': '560001', 'open': true, 'takeaway': true, 'delivery': true},
  ],
};

void main() {
  group('a scanned or pasted code', () {
    test('leads to a table or a restaurant', () {
      expect(Destination.read('https://order.example.in/q/qr-abc_123'), const TableCode('qr-abc_123'));
      expect(Destination.read(' qr-abc_123 '), const TableCode('qr-abc_123'));
      expect(Destination.read('https://order.example.in/restaurant/spice-house'), const RestaurantLink('spice-house'));
      expect(Destination.read('https://order.example.in/r/spice-house?utm=x'), const RestaurantLink('spice-house'));
      expect(Destination.read('https://order.example.in/restaurant/Bad_Slug'), isNull);
      expect(Destination.read('https://evil.example/login'), isNull);
      expect(Destination.read('not a code at all'), isNull);
      expect(Destination.read(''), isNull);
    });
  });

  late FakeServer server;
  late StreamController<Uri> opened;
  setUp(() {
    opened = StreamController<Uri>();
    server = FakeServer()..on('POST /auth/refresh', data: signedIn(customerPlace));
  });

  Future<void> open(WidgetTester tester) async {
    tester.view
      ..physicalSize = const Size(1080, 2400)
      ..devicePixelRatio = 2.5;
    addTearDown(tester.view.reset);
    final session = server.session(AppKind.customer, 'saved');
    await tester.pumpWidget(PlatformApp(session: session, links: opened.stream));
    await session.resume();
    await tester.pumpAndSettle();
    addTearDown(() async => tester.pumpWidget(const SizedBox()));
  }

  Future<void> tap(WidgetTester tester, Object what) async {
    final finder = what is Finder ? what : find.text(what as String);
    await tester.ensureVisible(finder.first);
    await tester.tap(finder.first);
    await tester.pumpAndSettle();
  }

  testWidgets('a guest types the table code, orders, and follows the order', (tester) async {
    server
      ..on(
        'GET /qr/qr-abc',
        data: {
          'restaurantName': 'Spice House',
          'branchName': 'Indiranagar',
          'signInRequired': true,
          'branches': [branch],
        },
      )
      ..on(
        'POST /qr/qr-abc/sessions',
        status: 201,
        data: {
          'sessionId': 's1',
          'branchId': 'b1',
          'tableLabel': 'T4',
          'menu': menu([dish('Dal')]),
        },
      )
      ..on('POST /orders/quote', data: quote)
      ..on('POST /orders', status: 201, data: anOrder())
      ..on('GET /orders/o1/tracking', data: tracking(status: 'CREATED', canCancel: true));
    await open(tester);
    expect(find.text('Scan the table code'), findsOneWidget);
    await tap(tester, 'Open');
    expect(find.textContaining('Type the code under the QR code'), findsOneWidget);
    await tester.enterText(find.widgetWithText(TextField, 'Code or link'), 'qr-abc');
    await tap(tester, 'Open');
    expect(find.text('You are at table T4'), findsOneWidget);
    await tap(tester, 'Dal');
    await tap(tester, 'Review 1 item');
    expect(find.text('₹189.00'), findsOneWidget);
    expect(find.text('Pay at the restaurant.'), findsOneWidget);
    await tap(tester, 'Place order');
    expect(find.text('Sent. Waiting for the restaurant'), findsOneWidget);
    expect(find.text('Order 261225-4'), findsOneWidget);
    final placed = server.calls.indexWhere((c) => c.method == 'POST' && c.url.path.endsWith('/orders'));
    expect(server.bodyOf(placed), {
      'branchId': 'b1',
      'fulfilment': 'DINE_IN',
      'tableSessionId': 's1',
      'lines': [
        {'menuItemId': 'dal', 'addonIds': <String>[], 'quantity': 1},
      ],
    });
    expect(server.calls[placed].headers['Idempotency-Key'], hasLength(32));
  });

  testWidgets('the phone camera opens a restaurant link; delivery asks where to', (tester) async {
    server
      ..on('GET /public/restaurants/spice', data: page)
      ..on('GET /public/restaurants/spice/menu', data: menu([dish('Dal')]))
      ..on(
        'GET /me/addresses',
        data: [
          {
            'id': 'a1',
            'label': 'Office',
            'address': {'line1': '9 Church St', 'city': 'Bengaluru', 'stateCode': '29', 'pinCode': '560001'},
          },
        ],
      )
      ..on('POST /orders/quote', data: {...quote, 'delivery': 3000, 'total': 21900})
      ..on('POST /orders', status: 201, data: anOrder())
      ..on('GET /orders/o1/tracking', data: tracking());
    await open(tester);
    opened.add(Uri.parse('https://order.example.in/restaurant/spice'));
    await tester.pumpAndSettle();
    expect(find.text('4.5 out of 5 from 2 reviews'), findsOneWidget);
    await tap(tester, 'Delivery');
    await tap(tester, 'See the menu');
    await tap(tester, 'Dal');
    await tap(tester, 'Review 1 item');
    expect(find.text('Where should we deliver?'), findsOneWidget);
    expect(tester.widget<FilledButton>(find.widgetWithText(FilledButton, 'Place order')).onPressed, isNull);
    await tap(tester, 'Deliver here');
    expect(find.text('Enter the name for the door'), findsOneWidget);
    await tap(tester, find.widgetWithText(ActionChip, 'Office'));
    await tester.enterText(find.widgetWithText(TextField, 'Name for the door'), 'Meera');
    await tester.enterText(find.widgetWithText(TextField, 'Mobile number'), '98765 43210');
    await tap(tester, 'Deliver here');
    expect(find.text('Deliver to Meera, +919876543210'), findsOneWidget);
    expect(find.text('₹30.00'), findsOneWidget);
    expect(find.textContaining('You can pay online once the restaurant has your order'), findsOneWidget);
    await tap(tester, 'Place order');
    final placed = server.calls.indexWhere((c) => c.method == 'POST' && c.url.path.endsWith('/orders'));
    expect(server.bodyOf(placed), {
      'branchId': 'b1',
      'fulfilment': 'DELIVERY',
      'deliveryAddress': {'name': 'Meera', 'phone': '+919876543210', 'line1': '9 Church St', 'city': 'Bengaluru', 'pinCode': '560001'},
      'lines': [
        {'menuItemId': 'dal', 'addonIds': <String>[], 'quantity': 1},
      ],
    });
    expect(find.text('The restaurant has your order'), findsOneWidget);
  });

  testWidgets('the scanner leads to the table', (tester) async {
    home.scanCode = (_) async => const TableCode('qr-abc');
    server
      ..on('GET /qr/qr-abc', data: {'restaurantName': 'Spice House', 'signInRequired': true, 'branches': <Json>[]})
      ..on('GET /me/orders', data: <Json>[]);
    await open(tester);
    await tap(tester, 'Scan the table code');
    expect(find.text('We are closed right now. Please ask the staff for help.'), findsOneWidget);
  });

  testWidgets('paying online opens Razorpay’s page; the order shows paid only when Razorpay confirms', (tester) async {
    final openedLinks = <Uri>[];
    links.openLink = (uri) async {
      openedLinks.add(uri);
      return true;
    };
    var answer = tracking(canPay: true);
    server
      ..onData('GET /orders/o1/tracking', () => answer)
      ..on(
        'GET /me/orders',
        data: [
          {
            'id': 'o1',
            'status': 'CONFIRMED',
            'fulfilment': 'TAKEAWAY',
            'total': 18900,
            'createdAt': '2026-12-25T06:00:00Z',
            'restaurantName': 'Spice House',
            'branchName': 'Indiranagar',
            'reviewed': false,
            'items': 1,
          },
        ],
      )
      ..on('POST /orders/o1/checkout', data: {'paymentId': 'p1', 'url': 'https://rzp.io/i/abc', 'amount': 18900, 'expiresAt': '2026-12-25T06:30:00Z'});
    await open(tester);
    await tap(tester, 'My orders');
    expect(find.text('Spice House'), findsOneWidget);
    await tap(tester, 'Spice House');
    answer = tracking(due: 0);
    await tap(tester, 'Pay ₹189.00 online');
    expect(openedLinks, [Uri.parse('https://rzp.io/i/abc')]);
    final pay = server.calls.lastWhere((c) => c.url.path.endsWith('/checkout'));
    expect(pay.headers['Idempotency-Key'], hasLength(32));
    expect(find.text('Waiting for Razorpay to confirm your payment.'), findsOneWidget);
    answer = tracking(paid: 18900, due: 0);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    await tester.pumpAndSettle();
    expect(find.text('Paid'), findsOneWidget);
    expect(find.text('Waiting for Razorpay to confirm your payment.'), findsNothing);
  });

  testWidgets('a finished order is reviewed once', (tester) async {
    var answer = tracking(status: 'COMPLETED', paid: 18900, due: 0, canReview: true);
    server
      ..onData('GET /orders/o1/tracking', () => answer)
      ..on(
        'GET /me/orders',
        data: [
          {
            'id': 'o1',
            'status': 'COMPLETED',
            'fulfilment': 'TAKEAWAY',
            'total': 18900,
            'createdAt': '2026-12-25T06:00:00Z',
            'restaurantName': 'Spice House',
            'branchName': 'Indiranagar',
            'reviewed': false,
            'items': 1,
          },
        ],
      )
      ..onData('POST /orders/o1/review', () {
        answer = tracking(status: 'COMPLETED', paid: 18900, due: 0, review: {'rating': 4, 'body': 'Good dal'});
        return {'id': 'r1', 'rating': 4};
      });
    await open(tester);
    await tap(tester, 'My orders');
    expect(find.textContaining('Add a review'), findsOneWidget);
    await tap(tester, 'Spice House');
    expect(find.text('Enjoy your meal'), findsOneWidget);
    await tap(tester, find.byTooltip('4 stars'));
    await tester.enterText(find.widgetWithText(TextField, 'Tell others (optional)'), 'Good dal');
    await tap(tester, 'Post review');
    expect(find.text('Your review: 4 out of 5'), findsOneWidget);
    expect(server.bodyOf(server.calls.indexWhere((c) => c.url.path.endsWith('/review'))), {'rating': 4, 'body': 'Good dal'});
  });

  testWidgets('saved addresses are added and deleted', (tester) async {
    var rows = <Json>[];
    server
      ..onData('GET /me/addresses', () => rows)
      ..onData('POST /me/addresses', () {
        rows = [
          {
            'id': 'a1',
            'label': 'Home',
            'address': {'line1': '4 Lake View', 'city': 'Bengaluru', 'stateCode': '29', 'pinCode': '560038'},
          },
        ];
        return rows.first;
      })
      ..onData('DELETE /me/addresses/a1', () {
        rows = [];
        return null;
      });
    await open(tester);
    await tap(tester, 'Account');
    await tap(tester, 'Saved addresses');
    expect(find.text('No saved addresses yet.'), findsOneWidget);
    await tap(tester, 'Save address');
    expect(find.text('Choose the state'), findsOneWidget);
    await tester.enterText(find.widgetWithText(TextField, 'Call it (optional)'), 'Home');
    await tester.enterText(find.widgetWithText(TextField, 'House and street'), '4 Lake View');
    await tester.enterText(find.widgetWithText(TextField, 'City'), 'Bengaluru');
    await tester.enterText(find.widgetWithText(TextField, 'PIN code'), '560038');
    await tap(tester, find.byType(DropdownButtonFormField<String>));
    await tap(tester, find.text('Karnataka').last);
    await tap(tester, 'Save address');
    expect(find.text('4 Lake View, Bengaluru, 560038'), findsOneWidget);
    final saved = server.calls.indexWhere((c) => c.method == 'POST' && c.url.path.endsWith('/me/addresses'));
    expect(server.bodyOf(saved), {
      'label': 'Home',
      'address': {'line1': '4 Lake View', 'city': 'Bengaluru', 'stateCode': '29', 'pinCode': '560038'},
    });
    await tap(tester, find.byTooltip('Delete Home'));
    expect(find.text('No saved addresses yet.'), findsOneWidget);
  });

  for (final brightness in Brightness.values) {
    testWidgets('ordering and tracking are readable and easy to tap in the ${brightness.name} theme, even with large text', (tester) async {
      server
        ..on('GET /public/restaurants/spice', data: page)
        ..on('GET /orders/o1/tracking', data: tracking(canPay: true, canCancel: true))
        ..on(
          'GET /me/orders',
          data: [
            {
              'id': 'o1',
              'status': 'CONFIRMED',
              'fulfilment': 'TAKEAWAY',
              'total': 18900,
              'createdAt': '2026-12-25T06:00:00Z',
              'restaurantName': 'Spice House',
              'branchName': 'Indiranagar',
              'reviewed': false,
              'items': 1,
            },
          ],
        );
      await open(tester);
      tester.platformDispatcher.platformBrightnessTestValue = brightness;
      tester.platformDispatcher.textScaleFactorTestValue = 2;
      tester.view
        ..physicalSize = const Size(720, 1280)
        ..devicePixelRatio = 2;
      addTearDown(tester.platformDispatcher.clearAllTestValues);
      final handle = tester.ensureSemantics();
      Future<void> check() async {
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
        await expectLater(tester, meetsGuideline(androidTapTargetGuideline));
        await expectLater(tester, meetsGuideline(labeledTapTargetGuideline));
        await expectLater(tester, meetsGuideline(textContrastGuideline));
      }

      await check();
      opened.add(Uri.parse('https://order.example.in/r/spice'));
      await check();
      await tester.pageBack();
      await tester.pumpAndSettle();
      await tap(tester, 'My orders');
      await check();
      await tap(tester, 'Spice House');
      await check();
      handle.dispose();
    });
  }
}
