import 'dart:convert';

import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:platform_mobile/app.dart';
import 'package:platform_mobile/core/api/api_client.dart';
import 'package:platform_mobile/core/live/live_updates.dart' as live;
import 'package:platform_mobile/core/session/session.dart';

import 'support/fake_server.dart';

Json aBill({int paid = 0, int pending = 0}) => {'id': 'bl1', 'label': 'Table T4', 'total': 42100, 'due': 42100 - paid - pending, 'paid': paid, 'pending': pending, 'status': 'OPEN'};

Json elite(String status) => {
  'plan': 'ELITE',
  'subscriptionStatus': status,
  'features': [
    {'feature': 'payments.online', 'included': true},
  ],
};

void main() {
  late FakeServer server;
  setUp(() {
    live.liveConnect = (uri) => FakeSocket(uri);
    server = FakeServer()
      ..on('POST /auth/refresh', data: signedIn(job('Spice House', 'Cashier', screen: 'TILL')))
      ..on('GET /branches', data: [branch])
      ..on('GET /orders', data: <Json>[])
      ..on('GET /tables', data: [tableOne])
      ..on('GET /me/notifications', data: <Json>[])
      ..on('POST /live/tickets', status: 503, code: 'UNAVAILABLE', message: 'Not in this test');
  });

  Future<void> open(WidgetTester tester, List<String> can, Json plan) async {
    server
      ..on('GET /me', data: profile(can: can))
      ..on('GET /me/entitlements', data: plan);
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

  const cashier = ['order.view', 'bill.view', 'payment.collect', 'table.view'];

  testWidgets('on Elite a cashier takes part of a bill in cash at the table, keyed once', (tester) async {
    var bill = aBill();
    server
      ..onData('GET /bills', () => [bill])
      ..onData('POST /bills/bl1/payments', () {
        bill = aBill(paid: 20000);
        return {'id': 'p1', 'method': 'CASH', 'amount': 20000, 'status': 'CAPTURED'};
      });
    await open(tester, cashier, elite('ACTIVE'));
    await tap(tester, 'Bills');
    expect(find.text('Not paid'), findsOneWidget);
    await tap(tester, find.bySemanticsLabel('Take payment for Table T4'));
    await tester.enterText(find.widgetWithText(TextField, 'Rupees'), '500');
    await tap(tester, 'Record payment');
    expect(find.text('Enter up to ₹421.00.'), findsOneWidget);
    await tester.enterText(find.widgetWithText(TextField, 'Rupees'), '200');
    await tap(tester, 'Record payment');
    expect(find.text('Cash payment of ₹200.00 taken.'), findsOneWidget);
    final post = server.calls.lastWhere((c) => c.url.path.endsWith('/payments'));
    expect(jsonDecode(post.body), {'method': 'CASH', 'amount': 20000});
    expect(post.headers['Idempotency-Key'], matches(RegExp(r'^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$')));
    await tap(tester, 'Done');
    expect(find.text('₹200.00 paid, ₹221.00 left'), findsOneWidget);
  });

  testWidgets('a payment link goes to the guest, and its address can be copied', (tester) async {
    String? copied;
    tester.binding.defaultBinaryMessenger.setMockMethodCallHandler(SystemChannels.platform, (call) async {
      if (call.method == 'Clipboard.setData') copied = (call.arguments as Map)['text'] as String?;
      return null;
    });
    server.on('POST /bills/bl1/payments', data: {'id': 'p2', 'method': 'PAYMENT_LINK', 'amount': 42100, 'status': 'PENDING', 'linkUrl': 'https://rzp.io/i/abc'});
    server.onData('GET /bills', () => [aBill()]);
    await open(tester, cashier, elite('ACTIVE'));
    await tap(tester, 'Bills');
    await tap(tester, find.bySemanticsLabel('Take payment for Table T4'));
    await tap(tester, 'Cash, into the register');
    await tap(tester, find.text('Payment link').last);
    await tester.enterText(find.widgetWithText(TextField, "Guest's mobile number"), '98765 43210');
    await tap(tester, 'Make payment link');
    expect(jsonDecode(server.calls.lastWhere((c) => c.url.path.endsWith('/payments')).body), {'method': 'PAYMENT_LINK', 'amount': 42100, 'guestPhone': '+919876543210'});
    expect(find.text('https://rzp.io/i/abc'), findsOneWidget);
    await tap(tester, 'Copy link');
    expect(copied, 'https://rzp.io/i/abc');
  });

  testWidgets('below Elite there is no Bills tab', (tester) async {
    await open(tester, cashier, {'plan': 'PRO', 'subscriptionStatus': 'ACTIVE', 'features': <Json>[]});
    expect(find.text('Bills'), findsNothing);
    expect(find.text('Tables'), findsOneWidget);
  });

  testWidgets('everyone sees when the subscription has ended, and who can renew it', (tester) async {
    server.onData('GET /bills', () => <Json>[]);
    await open(tester, cashier, elite('EXPIRED'));
    expect(find.textContaining('The subscription has ended. New orders have stopped'), findsOneWidget);
    expect(find.textContaining('The owner can renew it.'), findsOneWidget);
  });

  testWidgets('the owner is told where to pay during grace', (tester) async {
    await open(tester, [...cashier, 'subscription.manage'], {'plan': 'PRO', 'subscriptionStatus': 'GRACE', 'features': <Json>[]});
    expect(find.textContaining('Pay the open invoice on the website'), findsOneWidget);
  });
}
