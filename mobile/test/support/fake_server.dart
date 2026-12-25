import 'dart:async';
import 'dart:convert';

import 'package:async/async.dart';

import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:platform_mobile/core/api/api_client.dart';
import 'package:platform_mobile/core/api/token_store.dart';
import 'package:platform_mobile/core/session/session.dart';
import 'package:stream_channel/stream_channel.dart';
import 'package:web_socket_channel/web_socket_channel.dart';

class MemoryTokens implements TokenStore {
  MemoryTokens([this.value]);
  String? value;

  @override
  Future<String?> read() async => value;
  @override
  Future<void> write(String token) async => value = token;
  @override
  Future<void> clear() async => value = null;
}

/// Answers in the API's own envelope and remembers what was asked. An unexpected call fails the test.
class FakeServer {
  final calls = <http.Request>[];
  final _answers = <String, List<http.Response Function(http.Request)>>{};
  bool down = false;

  /// Answers queue up; the last one repeats.
  void on(String call, {int status = 200, Object? data, String? code, String message = 'OK', List<Json>? fields}) => onCall(
    call,
    (_) => http.Response(jsonEncode({'success': status < 400, 'message': message, 'data': data, 'code': code, 'fields': fields}), status, headers: {'content-type': 'application/json; charset=utf-8'}),
  );

  /// Answers with whatever [data] returns at the time of the call.
  void onData(String call, Object? Function() data) =>
      onCall(call, (_) => http.Response(jsonEncode({'success': true, 'message': 'OK', 'data': data()}), 200, headers: {'content-type': 'application/json; charset=utf-8'}));

  void onCall(String call, http.Response Function(http.Request) answer) => (_answers[call] ??= []).add(answer);

  bool answers(String call) => _answers.containsKey(call);

  late final client = MockClient((request) async {
    calls.add(request);
    if (down) throw http.ClientException('No route');
    final call = '${request.method} ${request.url.path.replaceFirst('/api/v1', '')}';
    final queue = _answers[call];
    if (queue == null) throw StateError('Unexpected call: $call');
    return (queue.length > 1 ? queue.removeAt(0) : queue.first)(request);
  });

  ApiClient api([String? savedToken]) => ApiClient(origin: 'https://api.test', client: client, tokens: MemoryTokens(savedToken));
  Session session(AppKind app, [String? savedToken]) => Session(app: app, api: api(savedToken));
  Json bodyOf(int call) => jsonDecode(calls[call].body) as Json;
  List<String> get paths => [for (final c in calls) c.url.path.replaceFirst('/api/v1', '')];
}

const customerPlace = {'kind': 'CUSTOMER', 'homeScreen': 'CUSTOMER'};
Json job(String restaurant, String role, {String screen = 'WAITER'}) => {'kind': 'STAFF', 'tenantId': 'id-$restaurant', 'restaurantName': restaurant, 'role': role, 'homeScreen': screen};
Json signedIn(Json place) => {'next': 'SIGNED_IN', 'experience': place, 'accessToken': 'access-1', 'refreshToken': 'refresh-1'};

Json profile({List<String> can = const ['menu.view', 'table.view', 'order.view', 'order.create', 'order.advance']}) => {
  'id': 'u1',
  'fullName': 'Ravi',
  'permissions': can,
  'branchIds': ['b1'],
  'theme': 'SYSTEM',
  'mfaEnabled': false,
  'experience': job('Spice House', 'Waiter'),
};
const branch = {'id': 'b1', 'name': 'Indiranagar', 'status': 'OPEN'};
const tableOne = {'id': 't1', 'branchId': 'b1', 'label': 'T1', 'seats': 4, 'active': true};
Json dish(String id, {int price = 18000, bool available = true, List<Json> variants = const [], List<Json> groups = const []}) => {
  'id': id.toLowerCase(),
  'name': id,
  'diet': 'VEG',
  'allergens': <String>[],
  'price': price,
  'available': available,
  'variants': variants,
  'addonGroups': groups,
};
Json menu(List<Json> items) => {
  'branchId': 'b1',
  'restaurant': <String, Object?>{},
  'categories': [
    {'name': 'Mains', 'items': items},
  ],
};
Json anOrder({String id = 'o1', String status = 'CONFIRMED', int version = 1, List<String> next = const ['CANCELLED'], String table = 'T1'}) => {
  'id': id,
  'number': '261220-7',
  'branchId': 'b1',
  'fulfilment': 'DINE_IN',
  'source': 'QR',
  'tableLabel': table,
  'status': status,
  'paymentStatus': 'UNPAID',
  'subtotal': 18000,
  'discount': 0,
  'tax': 900,
  'delivery': 0,
  'total': 18900,
  'version': version,
  'allowedNext': next,
  'createdAt': '2026-12-20T10:00:00Z',
  'lines': [
    {
      'id': 'l1',
      'name': 'Dal',
      'quantity': 2,
      'unitPrice': 9000,
      'lineTotal': 18000,
      'choices': ['Naan'],
      'instructions': 'Less spicy',
      'prep': 'WAITING',
    },
  ],
};

/// What every work screen asks for besides its own data: unread notices, and a live connection, refused here
/// unless a test sets up a fake one.
void workExtras(FakeServer server) => server
  ..on('GET /me/notifications', data: <Json>[])
  ..on('GET /me/entitlements', data: {'plan': 'PRO', 'subscriptionStatus': 'ACTIVE', 'features': <Json>[]})
  ..on('POST /live/tickets', status: 503, code: 'UNAVAILABLE', message: 'Not in this test');

/// What the work screen asks for as it opens.
void openWork(FakeServer server) => workExtras(
  server
    ..on('GET /me', data: profile())
    ..on('GET /branches', data: [branch])
    ..on('GET /tables', data: [tableOne])
    ..on('GET /orders', data: <Json>[]),
);

/// A WebSocket the test drives: [say] sends a message to the app, [end] closes it with a code.
class FakeSocket with StreamChannelMixin<Object?> implements WebSocketChannel {
  FakeSocket(this.uri);
  final Uri uri;
  final _incoming = StreamController<Object?>();
  final _outgoing = StreamController<Object?>();
  int? _code;

  void say(Json message) => _incoming.add(jsonEncode(message));
  Future<void> end(int code) async {
    _code = code;
    await _incoming.close();
  }

  @override
  Stream<Object?> get stream => _incoming.stream;
  @override
  late final WebSocketSink sink = _Sink(_outgoing.sink, () => _code ??= 1000);
  @override
  int? get closeCode => _code;
  @override
  String? get closeReason => null;
  @override
  String? get protocol => null;
  @override
  Future<void> get ready => Future.value();
}

class _Sink extends DelegatingStreamSink<Object?> implements WebSocketSink {
  _Sink(super.sink, this._onClose);
  final void Function() _onClose;
  @override
  Future<void> close([int? closeCode, String? closeReason]) {
    _onClose();
    return super.close();
  }
}

const ticket = {'ticket': 't1', 'expiresIn': 30, 'url': '/api/v1/live'};
