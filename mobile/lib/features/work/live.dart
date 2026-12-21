import 'dart:async';

import 'package:material_ui/material_ui.dart';

import '../../core/api/api_client.dart';
import '../../core/live/live_updates.dart';
import '../../core/theme/tokens.dart';

/// Gives the screens below it the app's one live connection.
class LiveScope extends InheritedNotifier<LiveUpdates> {
  const LiveScope({super.key, required LiveUpdates updates, required super.child}) : super(notifier: updates);

  static LiveUpdates? maybeOf(BuildContext context) => context.dependOnInheritedWidgetOfExactType<LiveScope>()?.notifier;
}

/// Loads something and keeps it fresh while the app is open. With a [LiveScope] above it, it loads again when a
/// message passes [refreshOn]; [every] is how often it asks while live updates are down, and once a minute as a
/// safety net while they arrive. A lost connection keeps the last answer on screen and says so.
class Live<T> extends StatefulWidget {
  const Live({super.key, required this.load, required this.builder, this.every, this.refreshOn});

  final Future<T> Function() load;
  final Widget Function(BuildContext context, T data, Future<void> Function() reload) builder;
  final Duration? every;
  final bool Function(LiveMessage message)? refreshOn;

  @override
  State<Live<T>> createState() => _LiveState<T>();
}

class _LiveState<T> extends State<Live<T>> with WidgetsBindingObserver {
  T? _data;
  ApiException? _problem;
  Timer? _timer;
  int _asked = 0;
  LiveUpdates? _updates;
  StreamSubscription<LiveMessage>? _listening;
  bool? _wasConnected;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    unawaited(_load());
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    final updates = LiveScope.maybeOf(context);
    if (updates != _updates) {
      unawaited(_listening?.cancel());
      _updates = updates;
      _listening = updates?.messages.listen((m) {
        if (widget.refreshOn?.call(m) ?? false) unawaited(_load());
      });
    }
    final connected = updates?.connected ?? false;
    // Back online: whatever happened meanwhile is fetched now.
    if (_wasConnected == false && connected) unawaited(_load());
    if (_wasConnected != connected) {
      _wasConnected = connected;
      _schedule();
    }
  }

  void _schedule() {
    _timer?.cancel();
    if (widget.every case final Duration every) {
      final connected = (_updates?.connected ?? false) && widget.refreshOn != null;
      final wait = connected && every < const Duration(minutes: 1) ? const Duration(minutes: 1) : every;
      _timer = Timer.periodic(wait, (_) => unawaited(_load()));
    }
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (widget.every == null) return;
    if (state == AppLifecycleState.resumed) {
      unawaited(_load());
      _schedule();
    } else if (state == AppLifecycleState.paused) {
      _timer?.cancel(); // a phone in a pocket should not keep asking
    }
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _timer?.cancel();
    unawaited(_listening?.cancel());
    super.dispose();
  }

  Future<void> _load() async {
    final mine = ++_asked;
    T? data;
    ApiException? problem;
    try {
      data = await widget.load();
    } on ApiException catch (e) {
      problem = e;
    }
    // A slow early answer must not replace a newer one.
    if (!mounted || mine != _asked) return;
    setState(() {
      _data = data ?? _data;
      _problem = problem;
    });
  }

  @override
  Widget build(BuildContext context) {
    final data = _data;
    final problem = _problem;
    if (data == null) {
      if (problem == null) return const Center(child: CircularProgressIndicator(semanticsLabel: 'Loading'));
      return Center(
        child: Padding(
          padding: const EdgeInsets.all(Tokens.spaceLg),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            spacing: Tokens.spaceMd,
            children: [
              Text(problem.message, textAlign: TextAlign.center),
              FilledButton(onPressed: _load, child: const Text('Try again')),
            ],
          ),
        ),
      );
    }
    return Column(
      children: [
        if (problem != null)
          Semantics(
            liveRegion: true,
            child: Container(
              width: double.infinity,
              color: Theme.of(context).colorScheme.error,
              padding: const EdgeInsets.symmetric(horizontal: Tokens.spaceMd, vertical: Tokens.spaceSm),
              child: Text(problem.isOffline ? 'No connection. This may be out of date.' : problem.message, style: TextStyle(color: Theme.of(context).colorScheme.onError)),
            ),
          ),
        Expanded(child: widget.builder(context, data, _load)),
      ],
    );
  }
}

void showProblem(BuildContext context, String message) => ScaffoldMessenger.of(context)
  ..clearSnackBars()
  ..showSnackBar(SnackBar(content: Text(message)));
