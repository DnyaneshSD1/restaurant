import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:platform_mobile/app.dart';
import 'package:platform_mobile/core/api/api_client.dart';
import 'package:platform_mobile/core/live/live_updates.dart' as live;
import 'package:platform_mobile/core/session/session.dart';
import 'package:platform_mobile/features/work/today_screen.dart';

import 'support/fake_server.dart';

Json today({List<Json>? lowStock}) => {
  'from': '2026-12-25',
  'to': '2026-12-25',
  'sales': 4210000,
  'netSales': 4010000,
  'paid': 3800000,
  'bills': 95,
  'orders': 120,
  'pending': 6,
  'completed': 110,
  'cancelled': 4,
  'averageOrder': 36293,
  'previous': {'from': '2026-12-24', 'to': '2026-12-24', 'sales': 3760000, 'orders': 100, 'averageOrder': 37600},
  'trendBy': 'HOUR',
  'trend': <Json>[],
  'bestSellers': [
    {'menuItemId': 'b', 'name': 'Biryani', 'quantity': 41, 'revenue': 1230000},
  ],
  'payments': [
    {'method': 'UPI', 'payments': 80, 'amount': 3000000, 'refunded': 0},
  ],
  'lowStock': lowStock,
  'branches': null,
  'staff': null,
  'locked': <String>[],
  'generatedAt': '2026-12-25T16:00:00Z',
};

void main() {
  late FakeServer server;
  setUp(() {
    live.liveConnect = (uri) => FakeSocket(uri);
    server = FakeServer()
      ..on('POST /auth/refresh', data: signedIn(job('Spice House', 'Manager')))
      ..on('GET /branches', data: [branch])
      ..on('GET /tables', data: <Json>[])
      ..on('GET /orders', data: <Json>[])
      ..on('GET /me/notifications', data: <Json>[])
      ..on('POST /live/tickets', status: 503, code: 'UNAVAILABLE', message: 'Not in this test');
  });

  Future<void> open(WidgetTester tester, {required List<String> can, List<String> features = const ['dashboard.basic']}) async {
    server
      ..on('GET /me', data: profile(can: can))
      ..on(
        'GET /me/entitlements',
        data: {
          'plan': 'PRO',
          'subscriptionStatus': 'ACTIVE',
          'features': [
            for (final f in features) {'feature': f, 'included': true},
          ],
        },
      );
    final session = server.session(AppKind.staff, 'saved');
    await tester.pumpWidget(PlatformApp(session: session));
    await session.resume();
    await tester.pumpAndSettle();
    addTearDown(() async => tester.pumpWidget(const SizedBox()));
  }

  test('the comparison reads as a manager would say it', () {
    expect(TodayScreen.compared(4210000, 3760000), '+12% on yesterday');
    expect(TodayScreen.compared(900, 1000), '-10% on yesterday');
    expect(TodayScreen.compared(500, 0), 'No sales yesterday to compare with');
  });

  testWidgets('a manager opens on today: sales against yesterday, orders, best sellers, money taken and low stock', (tester) async {
    server.on(
      'GET /dashboard',
      data: today(
        lowStock: [
          {'ingredientId': 'p', 'name': 'Paneer', 'unit': 'g', 'quantity': 400, 'reorderLevel': 1000, 'branchId': 'b1', 'branch': 'Main'},
        ],
      ),
    );
    await open(tester, can: const ['report.basic', 'table.view', 'order.view']);
    expect(find.text('Today'), findsWidgets);
    expect(find.text('₹42,100.00'), findsOneWidget);
    expect(find.text('+12% on yesterday'), findsOneWidget);
    expect(find.text('95 bills settled'), findsOneWidget);
    expect(find.text('6 open, 110 done, 4 cancelled'), findsOneWidget);
    expect(find.text('1. Biryani'), findsOneWidget);
    expect(find.text('41 sold'), findsOneWidget);
    expect(find.text('₹30,000.00'), findsOneWidget);
    await tester.scrollUntilVisible(find.text('400 g'), 200);
    expect(find.text('400 g'), findsOneWidget);
    expect(server.calls.lastWhere((c) => c.url.path.endsWith('/dashboard')).url.queryParameters['branchId'], 'b1');
    expect(find.text('Takeaway order'), findsNothing);
    await tester.tap(find.text('Tables'));
    await tester.pumpAndSettle();
    expect(find.text('Takeaway order'), findsNothing); // no order.create here
  });

  testWidgets('without stock alerts in the plan there is no low-stock list', (tester) async {
    server.on('GET /dashboard', data: today());
    await open(tester, can: const ['report.basic', 'order.view']);
    expect(find.text('Money taken'), findsOneWidget);
    expect(find.text('Low stock', skipOffstage: false), findsNothing);
  });

  testWidgets('without report access, or without the dashboard in the plan, there is no Today tab', (tester) async {
    server.on('GET /dashboard', data: today());
    await open(tester, can: const ['order.view', 'table.view']);
    expect(find.text('Money taken'), findsNothing);
    expect(server.paths, isNot(contains('/dashboard')));
  });

  testWidgets('a plan without the dashboard hides the tab even for a manager', (tester) async {
    server.on('GET /dashboard', data: today());
    await open(tester, can: const ['report.basic', 'order.view', 'table.view'], features: const []);
    expect(find.text('Money taken'), findsNothing);
    expect(server.paths, isNot(contains('/dashboard')));
  });
}
