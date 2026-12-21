import 'dart:async';
import 'dart:convert';
import 'dart:math';

import 'package:flutter/foundation.dart';
import 'package:web_socket_channel/web_socket_channel.dart';

import '../api/api_client.dart';

/// What the server says changed. It never carries the order itself: screens ask the API again, with the usual checks.
class LiveMessage {
  LiveMessage.from(Json j)
    : type = j['type'] as String? ?? '',
      event = j['event'] as String?,
      orderId = j['orderId'] as String?,
      status = j['status'] as String?,
      title = j['title'] as String?,
      body = j['body'] as String?;
  final String type;
  final String? event, orderId, status, title, body;
}

/// Opens a connection. Tests swap [liveConnect] for a fake.
typedef Connect = WebSocketChannel Function(Uri uri);
WebSocketChannel _connect(Uri uri) => WebSocketChannel.connect(uri);
@visibleForTesting
Connect liveConnect = _connect;

/// Waits longer after each failure, up to half a minute, so a server restart is not flooded.
Duration backoff(int failures) => Duration(milliseconds: min(30000, 1000 * pow(2, max(0, failures - 1)).toInt()));

/// One connection for the signed-in app. It asks for a one-time ticket, so the access token never goes into a URL.
/// The server closes it every ten minutes (4000) to check the session again; 4401 means signed out.
class LiveUpdates extends ChangeNotifier {
  LiveUpdates(this.api, {Connect? connect}) : _connectTo = connect ?? liveConnect;

  final ApiClient api;
  final Connect _connectTo;
  final _messages = StreamController<LiveMessage>.broadcast();
  WebSocketChannel? _channel;
  StreamSubscription<Object?>? _listening;
  Timer? _retry;
  int _failures = 0;
  bool _stopped = true;
  bool connected = false;

  Stream<LiveMessage> get messages => _messages.stream;

  void start() {
    if (!_stopped) return;
    _stopped = false;
    unawaited(_open());
  }

  /// Closes the connection, for example while the app is in the background.
  void stop() {
    _stopped = true;
    _retry?.cancel();
    unawaited(_listening?.cancel());
    unawaited(_channel?.sink.close(1000));
    _channel = null;
    _set(false);
  }

  Future<void> _open() async {
    final Uri uri;
    try {
      final ticket = await api.post('/live/tickets') as Json;
      final base = Uri.parse(api.origin);
      uri = base.replace(scheme: base.scheme == 'https' ? 'wss' : 'ws', path: ticket['url']! as String, queryParameters: {'ticket': ticket['ticket']! as String});
    } on Object {
      return _again();
    }
    if (_stopped) return;
    try {
      final channel = _connectTo(uri);
      _channel = channel;
      await channel.ready;
      if (_stopped || _channel != channel) return;
      _failures = 0;
      _set(true);
      _listening = channel.stream.listen(_receive, onDone: () => _closed(channel), onError: (_) => _closed(channel), cancelOnError: true);
    } on Object {
      _again();
    }
  }

  void _receive(Object? data) {
    try {
      _messages.add(LiveMessage.from(jsonDecode(data! as String) as Json));
    } on Object {
      // Not a message we understand; ignore it.
    }
  }

  void _closed(WebSocketChannel channel) {
    if (_channel != channel || _stopped) return;
    _channel = null;
    _set(false);
    switch (channel.closeCode) {
      case 4401:
        _stopped = true; // signed out: the next call to the API will say so
      case 4000:
        unawaited(_open());
      default:
        _again();
    }
  }

  void _again() {
    if (_stopped) return;
    _failures += 1;
    _set(false);
    _retry?.cancel();
    _retry = Timer(backoff(_failures), () => unawaited(_open()));
  }

  void _set(bool value) {
    if (connected == value) return;
    connected = value;
    notifyListeners();
  }

  @override
  void dispose() {
    stop();
    unawaited(_messages.close());
    super.dispose();
  }
}
