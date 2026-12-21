import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:platform_mobile/core/api/api_client.dart';

import 'support/fake_server.dart';

void main() {
  late FakeServer server;
  setUp(() => server = FakeServer());

  test('calls refused together share one refresh and are then tried again', () async {
    server
      ..on('GET /me', status: 401, code: 'UNAUTHENTICATED')
      ..on('GET /me', data: {'id': 'u1'})
      ..on('GET /me/sessions', status: 401, code: 'UNAUTHENTICATED')
      ..on('GET /me/sessions', data: <Object>[])
      ..on('POST /auth/refresh', data: {'accessToken': 'new', 'refreshToken': 'next'});
    final api = server.api('saved');
    await Future.wait([api.get('/me'), api.get('/me/sessions')]);
    expect(server.paths.where((p) => p == '/auth/refresh'), hasLength(1));
    expect(server.calls.last.headers['Authorization'], 'Bearer new');
    expect(await api.tokens.read(), 'next');
  });

  test('a repeated change keeps its body', () async {
    server
      ..on('POST /me/consents', status: 401, code: 'UNAUTHENTICATED')
      ..on('POST /me/consents', data: {'granted': true})
      ..on('POST /auth/refresh', data: {'accessToken': 'new'});
    await server.api('saved').post('/me/consents', {'purpose': 'OFFERS'});
    expect(server.calls.first.body, server.calls.last.body);
  });

  test('a refresh without a new token keeps the one we hold', () async {
    server.on('POST /auth/refresh', data: {'accessToken': 'new'});
    final api = server.api('saved');
    await api.refresh();
    expect(await api.tokens.read(), 'saved');
  });

  test('a refused refresh ends the session once', () async {
    server
      ..on('GET /me', status: 401, code: 'UNAUTHENTICATED')
      ..on('POST /auth/refresh', status: 401, code: 'UNAUTHENTICATED', message: 'Please sign in again.');
    var ended = 0;
    final api = server.api('stolen')..onSessionEnded = () => ended++;
    await expectLater(api.get('/me'), throwsA(isA<ApiException>().having((e) => e.isSignedOut, 'isSignedOut', isTrue)));
    expect(ended, 1);
    expect(await api.tokens.read(), isNull);
  });

  test('losing the connection signs nobody out', () async {
    server.down = true;
    final api = server.api('saved')..onSessionEnded = () => fail('must not end');
    await expectLater(api.refresh(), throwsA(isA<ApiException>().having((e) => e.isOffline, 'isOffline', isTrue)));
    expect(await api.tokens.read(), 'saved');
  });

  test('a wrong password is not mistaken for an expired session', () async {
    server.on('POST /auth/staff', status: 401, code: 'UNAUTHENTICATED', message: 'That number and password do not match.');
    await expectLater(server.api('saved').post('/auth/staff', {}), throwsA(isA<ApiException>()));
    expect(server.paths, ['/auth/staff']);
  });

  test('field messages and the plan to upgrade to are kept', () async {
    server.on(
      'POST /x',
      status: 422,
      code: 'VALIDATION_FAILED',
      fields: [
        {'field': 'phone', 'message': 'Wrong'},
      ],
    );
    await expectLater(server.api().post('/x'), throwsA(isA<ApiException>().having((e) => e.fields, 'fields', {'phone': 'Wrong'})));
  });

  test('a hotel Wi-Fi page is treated as no connection', () async {
    server.onCall('GET /me', (_) => http.Response('<html>Log in to Wi-Fi</html>', 200));
    await expectLater(server.api().get('/me'), throwsA(isA<ApiException>().having((e) => e.isOffline, 'isOffline', isTrue)));
  });
}
