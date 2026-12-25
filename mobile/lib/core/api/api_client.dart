import 'dart:async';
import 'dart:convert';

import 'package:flutter/foundation.dart';
import 'package:http/http.dart' as http;

import 'token_store.dart';

typedef Json = Map<String, Object?>;

/// A refusal from the server, or no answer at all. [message] is written for people.
class ApiException implements Exception {
  const ApiException(this.code, this.message, {this.status = 0, this.fields = const {}, this.requiredPlan});

  static const offline = ApiException('NETWORK', 'We could not reach the server. Check your connection and try again.');

  final String code;
  final String message;
  final int status;
  final Map<String, String> fields;
  final String? requiredPlan;

  bool get isOffline => code == 'NETWORK';
  bool get isSignedOut => status == 401;

  @override
  String toString() => 'ApiException($status $code)';
}

/// Talks to the API. A call refused as signed out is tried once more after a refresh. Calls refused
/// together share one refresh: the server treats a second use of the same token as theft.
class ApiClient {
  ApiClient({required this.origin, required this.client, required this.tokens});

  final String origin;
  final http.Client client;
  final TokenStore tokens;

  /// Called when the session cannot be saved, so the app can return to sign-in.
  void Function()? onSessionEnded;

  String? _access;
  Future<Json>? _refreshing;

  Future<Object?> get(String path) => _send('GET', path, null);

  /// A list with the cursor for the next page, which is null on the last.
  Future<({List<Json> rows, String? next})> page(String path) async {
    final body = await _send('GET', path, null, null, true) as Json;
    return (rows: (body['data'] as List<Object?>? ?? const []).cast<Json>(), next: body['nextCursor'] as String?);
  }

  Future<Object?> delete(String path) => _send('DELETE', path, null);

  /// [key] makes a repeat safe: the server returns the first result instead of acting twice.
  Future<Object?> post(String path, [Json? body, String? key]) => _send('POST', path, body, key);

  Future<Object?> _send(String method, String path, Json? body, [String? key, bool whole = false]) async {
    var response = await _once(method, path, body, key);
    // On the sign-in calls a 401 means a wrong password, except when choosing a place.
    final mayRefresh = !path.startsWith('/auth/') || path == '/auth/experience';
    if (response.statusCode == 401 && mayRefresh) {
      await refresh();
      response = await _once(method, path, body, key);
    }
    return _data(response, whole: whole);
  }

  /// Swaps the stored token for a fresh pair and returns the sign-in result.
  Future<Json> refresh() => _refreshing ??= _refresh().whenComplete(() => _refreshing = null);

  Future<Json> _refresh() async {
    final token = await tokens.read();
    try {
      if (token == null) throw const ApiException('UNAUTHENTICATED', 'Please sign in.', status: 401);
      final result = _data(await _once('POST', '/auth/refresh', {'refreshToken': token}))! as Json;
      await remember(result);
      return result;
    } on ApiException catch (e) {
      // Without a connection nobody is signed out: the token may still be good.
      if (e.isSignedOut) {
        await forget();
        onSessionEnded?.call();
      }
      rethrow;
    }
  }

  Future<void> remember(Json result) async {
    if (result['accessToken'] case final String access) _access = access;
    // Absent when another refresh has just replaced it; the one we hold is then the newest.
    if (result['refreshToken'] case final String refresh) await tokens.write(refresh);
  }

  Future<void> forget() async {
    _access = null;
    await tokens.clear();
  }

  Future<http.Response> _once(String method, String path, Json? body, [String? key]) async {
    final request = http.Request(method, Uri.parse('$origin/api/v1$path'))
      ..headers.addAll({
        'X-Client': 'app',
        'User-Agent': 'RestaurantPlatform/1.0 (${defaultTargetPlatform == TargetPlatform.iOS ? 'iOS' : 'Android'})',
        if (key != null) 'Idempotency-Key': key,
        if (_access != null) 'Authorization': 'Bearer $_access',
      });
    if (body != null) {
      request.headers['Content-Type'] = 'application/json';
      request.body = jsonEncode(body);
    }
    try {
      return await http.Response.fromStream(await client.send(request).timeout(const Duration(seconds: 15)));
    } on TimeoutException {
      throw ApiException.offline;
    } on http.ClientException {
      throw ApiException.offline;
    }
  }

  static Object? _data(http.Response response, {bool whole = false}) {
    final Json body;
    try {
      body = jsonDecode(utf8.decode(response.bodyBytes)) as Json;
    } on FormatException {
      throw ApiException.offline; // a proxy or captive portal answered, not our server
    } on TypeError {
      throw ApiException.offline;
    }
    if (response.statusCode < 400) return whole ? body : body['data'];
    throw ApiException(
      body['code'] as String? ?? 'UNKNOWN',
      body['message'] as String? ?? 'Something went wrong. Please try again.',
      status: response.statusCode,
      fields: {for (final f in (body['fields'] as List<Object?>? ?? const []).cast<Json>()) f['field']! as String: f['message']! as String},
      requiredPlan: body['requiredPlan'] as String?,
    );
  }
}
