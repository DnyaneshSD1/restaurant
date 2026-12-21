import 'package:flutter_test/flutter_test.dart';
import 'package:platform_mobile/core/api/api_client.dart';
import 'package:platform_mobile/core/session/session.dart';

import 'support/fake_server.dart';

void main() {
  late FakeServer server;
  setUp(() => server = FakeServer());

  test('a first launch asks to sign in without calling the server', () async {
    final session = server.session(AppKind.customer);
    await session.resume();
    expect(session.state, isA<SignedOut>());
    expect(server.calls, isEmpty);
  });

  test('a saved session resumes', () async {
    server.on('POST /auth/refresh', data: signedIn(job('Spice House', 'Waiter')));
    final session = server.session(AppKind.staff, 'saved');
    await session.resume();
    expect((session.state as SignedIn).place.restaurantName, 'Spice House');
  });

  test('a launch without a connection keeps the session and can be retried', () async {
    server.down = true;
    final session = server.session(AppKind.staff, 'saved');
    await session.resume();
    expect(session.state, isA<Unreachable>());
    server
      ..down = false
      ..on('POST /auth/refresh', data: signedIn(job('Spice House', 'Waiter')));
    await session.resume();
    expect(session.state, isA<SignedIn>());
  });

  test('the customer app goes straight to ordering for someone who also has a job', () async {
    server
      ..on(
        'POST /auth/codes/verify',
        data: {
          'next': 'CHOOSE_EXPERIENCE',
          'experiences': [job('Spice House', 'Waiter'), customerPlace],
          'accessToken': 'a',
          'refreshToken': 'r',
        },
      )
      ..on('POST /auth/experience', data: signedIn(customerPlace));
    final session = server.session(AppKind.customer);
    await session.verifyCode('+919876543210', '123456');
    expect((session.state as SignedIn).place.kind, 'CUSTOMER');
    expect(server.bodyOf(1), {'kind': 'CUSTOMER'});
  });

  test('the staff app asks only when there are two jobs', () async {
    server.on(
      'POST /auth/staff',
      data: {
        'next': 'CHOOSE_EXPERIENCE',
        'experiences': [job('Aroma', 'Waiter'), job('Biryani Point', 'Chef')],
        'accessToken': 'a',
        'refreshToken': 'r',
      },
    );
    final session = server.session(AppKind.staff);
    await session.signInStaff('+919876543210', 'secret');
    expect((session.state as Choosing).places.map((p) => p.restaurantName), ['Aroma', 'Biryani Point']);
  });

  test('a customer cannot enter the staff app', () async {
    server
      ..on('POST /auth/codes/verify', data: signedIn(customerPlace))
      ..on('POST /auth/sign-out');
    final session = server.session(AppKind.staff);
    await expectLater(session.verifyCode('+919876543210', '123456'), throwsA(isA<ApiException>().having((e) => e.code, 'code', 'NO_PLACE')));
    expect(session.state, isA<SignedOut>());
    expect(await session.api.tokens.read(), isNull);
  });

  test('signing out works offline', () async {
    server.down = true;
    final session = server.session(AppKind.staff, 'saved');
    await session.signOut();
    expect(session.state, isA<SignedOut>());
    expect(await session.api.tokens.read(), isNull);
  });

  test('a session ended elsewhere returns to sign-in at the next call', () async {
    server
      ..on('GET /me', status: 401, code: 'UNAUTHENTICATED')
      ..on('POST /auth/refresh', status: 401, code: 'UNAUTHENTICATED');
    final session = server.session(AppKind.staff, 'saved');
    await expectLater(session.api.get('/me'), throwsA(isA<ApiException>()));
    expect(session.state, isA<SignedOut>());
  });
}
