import 'dart:async';

import 'package:material_ui/material_ui.dart';

import '../../core/api/api_client.dart';
import '../../core/theme/tokens.dart';

/// Loads something and, with [every], keeps it fresh while the app is open. A lost connection keeps the last
/// answer on screen and says so. Live updates replace the repeated asking in Phase 4.
class Live<T> extends StatefulWidget {
  const Live({super.key, required this.load, required this.builder, this.every});

  final Future<T> Function() load;
  final Widget Function(BuildContext context, T data, Future<void> Function() reload) builder;
  final Duration? every;

  @override
  State<Live<T>> createState() => _LiveState<T>();
}

class _LiveState<T> extends State<Live<T>> with WidgetsBindingObserver {
  T? _data;
  ApiException? _problem;
  Timer? _timer;
  int _asked = 0;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    unawaited(_load());
    _schedule();
  }

  void _schedule() {
    _timer?.cancel();
    if (widget.every case final Duration every) _timer = Timer.periodic(every, (_) => unawaited(_load()));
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
          child: Column(mainAxisSize: MainAxisSize.min, spacing: Tokens.spaceMd, children: [Text(problem.message, textAlign: TextAlign.center), FilledButton(onPressed: _load, child: const Text('Try again'))]),
        ),
      );
    }
    return Column(children: [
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
    ]);
  }
}

void showProblem(BuildContext context, String message) => ScaffoldMessenger.of(context)
  ..clearSnackBars()
  ..showSnackBar(SnackBar(content: Text(message)));
