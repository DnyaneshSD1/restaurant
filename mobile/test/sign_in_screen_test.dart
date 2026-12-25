import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:platform_mobile/app.dart';
import 'package:platform_mobile/core/session/session.dart';

import 'support/fake_server.dart';

void main() {
  late FakeServer server;
  setUp(() => openWork(server = FakeServer()));

  Future<Session> open(WidgetTester tester, AppKind app, {String? saved}) async {
    final session = server.session(app, saved);
    await tester.pumpWidget(PlatformApp(session: session));
    addTearDown(() async => tester.pumpWidget(const SizedBox())); // stops the timers
    await session.resume();
    await tester.pumpAndSettle();
    return session;
  }

  Finder field(String label) => find.widgetWithText(TextField, label);

  testWidgets('a customer signs in with a code, which submits itself', (tester) async {
    server
      ..on('POST /auth/codes', data: {'expiresInSeconds': 300, 'resendInSeconds': 30})
      ..on('POST /auth/codes/verify', data: signedIn(customerPlace));
    await open(tester, AppKind.customer);
    await tester.enterText(field('Mobile number'), '98765 43210');
    await tester.tap(find.text('Send code'));
    await tester.pumpAndSettle(const Duration(milliseconds: 50));
    expect(find.text('Sent to +919876543210'), findsOneWidget);
    await tester.enterText(field('Code'), '123456');
    await tester.pumpAndSettle();
    expect(find.text('Scan the table code'), findsOneWidget);
    expect(server.bodyOf(1), {'phone': '+919876543210', 'code': '123456'});
  });

  testWidgets('another code can be sent only after the wait', (tester) async {
    server.on('POST /auth/codes', data: {'expiresInSeconds': 300, 'resendInSeconds': 3});
    await open(tester, AppKind.customer);
    await tester.enterText(field('Mobile number'), '9876543210');
    await tester.tap(find.text('Send code'));
    await tester.pump();
    await tester.pump();
    expect(find.text('Send again in 3s'), findsOneWidget);
    await tester.pump(const Duration(seconds: 1));
    await tester.pump(const Duration(seconds: 1));
    await tester.pump(const Duration(seconds: 1));
    await tester.tap(find.text('Send again'));
    await tester.pump();
    await tester.pump();
    expect(server.paths, ['/auth/codes', '/auth/codes']);
    expect(find.text('Send again in 3s'), findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('a wrong number is explained and nothing is sent', (tester) async {
    await open(tester, AppKind.customer);
    await tester.enterText(field('Mobile number'), '12345');
    await tester.tap(find.text('Send code'));
    await tester.pump();
    expect(find.text('Enter a 10-digit mobile number'), findsOneWidget);
    expect(server.calls, isEmpty);
  });

  testWidgets('a waiter lands at the restaurant with no role question', (tester) async {
    server.on('POST /auth/staff', data: signedIn(job('Spice House', 'Waiter')));
    await open(tester, AppKind.staff);
    await tester.enterText(field('Mobile number'), '9876543210');
    await tester.enterText(field('Password'), 'a long sentence');
    await tester.tap(find.text('Sign in'));
    await tester.pumpAndSettle();
    expect(find.text('Spice House'), findsOneWidget);
    expect(find.text('Free, 4 seats'), findsOneWidget);
  });

  testWidgets('a wrong password shows the message and the form still works', (tester) async {
    server
      ..on('POST /auth/staff', status: 401, code: 'UNAUTHENTICATED', message: 'That number and password do not match.')
      ..on('POST /auth/staff', data: signedIn(job('Spice House', 'Waiter')));
    await open(tester, AppKind.staff);
    await tester.enterText(field('Mobile number'), '9876543210');
    await tester.enterText(field('Password'), 'wrong');
    await tester.tap(find.text('Sign in'));
    await tester.pumpAndSettle();
    expect(find.text('That number and password do not match.'), findsOneWidget);
    await tester.tap(find.text('Sign in'));
    await tester.pumpAndSettle();
    expect(find.text('Spice House'), findsOneWidget);
  });

  testWidgets('someone with two jobs picks a restaurant', (tester) async {
    server
      ..on(
        'POST /auth/staff',
        data: {
          'next': 'CHOOSE_EXPERIENCE',
          'experiences': [job('Aroma', 'Waiter'), job('Biryani Point', 'Chef')],
          'accessToken': 'a',
          'refreshToken': 'r',
        },
      )
      ..on('POST /auth/experience', data: signedIn(job('Biryani Point', 'Chef', screen: 'KITCHEN')));
    await open(tester, AppKind.staff);
    await tester.enterText(field('Mobile number'), '9876543210');
    await tester.enterText(field('Password'), 'a long sentence');
    await tester.tap(find.text('Sign in'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Biryani Point'));
    await tester.pumpAndSettle();
    expect(server.bodyOf(1), {'kind': 'STAFF', 'tenantId': 'id-Biryani Point'});
    expect(find.text('Biryani Point'), findsOneWidget);
    expect(find.text('Free, 4 seats'), findsOneWidget);
  });

  testWidgets('two-step sign-in asks for a code', (tester) async {
    server
      ..on('POST /auth/staff', data: {'next': 'MFA', 'mfaChallengeId': 'c1'})
      ..on('POST /auth/mfa', data: signedIn(job('Spice House', 'Owner', screen: 'PORTAL')));
    await open(tester, AppKind.staff);
    await tester.enterText(field('Mobile number'), '9876543210');
    await tester.enterText(field('Password'), 'a long sentence');
    await tester.tap(find.text('Sign in'));
    await tester.pumpAndSettle();
    await tester.enterText(field('Code'), '654321');
    await tester.tap(find.text('Continue'));
    await tester.pumpAndSettle();
    expect(server.bodyOf(1), {'challengeId': 'c1', 'code': '654321'});
    expect(find.text('Spice House'), findsOneWidget);
  });

  testWidgets('no connection at launch offers another try', (tester) async {
    server.down = true;
    await open(tester, AppKind.staff, saved: 'saved');
    expect(find.text('No connection'), findsOneWidget);
    server
      ..down = false
      ..on('POST /auth/refresh', data: signedIn(job('Spice House', 'Waiter')));
    await tester.tap(find.text('Try again'));
    await tester.pumpAndSettle();
    expect(find.text('Spice House'), findsOneWidget);
  });

  testWidgets('signing out returns to the start', (tester) async {
    server
      ..on('POST /auth/refresh', data: signedIn(job('Spice House', 'Waiter')))
      ..on('POST /auth/sign-out');
    await open(tester, AppKind.staff, saved: 'saved');
    await tester.tap(find.text('Sign out'));
    await tester.pumpAndSettle();
    expect(find.text('Staff sign-in'), findsOneWidget);
    expect(server.bodyOf(server.paths.indexOf('/auth/sign-out')), {'refreshToken': 'refresh-1'});
  });

  testWidgets('delivery staff open on their own deliveries', (tester) async {
    server = FakeServer();
    workExtras(
      server
        ..on('POST /auth/refresh', data: signedIn(job('Spice House', 'Delivery staff', screen: 'DELIVERY')))
        ..on('GET /me', data: profile(can: const ['order.view', 'delivery.perform']))
        ..on('GET /branches', data: [branch])
        ..on('GET /orders', data: const <Object>[])
        ..on('GET /deliveries/mine', data: const <Object>[]),
    );
    await open(tester, AppKind.staff, saved: 'saved');
    expect(find.textContaining('Nothing to deliver right now'), findsOneWidget);
    expect(find.text('Deliveries'), findsOneWidget);
  });

  for (final brightness in Brightness.values) {
    testWidgets('the form is readable and easy to tap in the ${brightness.name} theme, even with large text', (tester) async {
      tester.platformDispatcher.platformBrightnessTestValue = brightness;
      tester.platformDispatcher.textScaleFactorTestValue = 2;
      tester.view.physicalSize = const Size(720, 1280);
      tester.view.devicePixelRatio = 2;
      addTearDown(tester.platformDispatcher.clearAllTestValues);
      addTearDown(tester.view.reset);
      final handle = tester.ensureSemantics();
      await open(tester, AppKind.staff);
      expect(tester.takeException(), isNull);
      await expectLater(tester, meetsGuideline(androidTapTargetGuideline));
      await expectLater(tester, meetsGuideline(labeledTapTargetGuideline));
      await expectLater(tester, meetsGuideline(textContrastGuideline));
      handle.dispose();
    });
  }
}
