import 'dart:async';

import 'package:material_ui/material_ui.dart';

import '../../core/api/api_client.dart';
import '../../core/money.dart';
import '../../core/open_link.dart';
import '../../core/theme/tokens.dart';
import '../work/live.dart';
import '../work/models.dart' show newKey, statusWords;
import 'models.dart';

const _headline = {'CREATED': 'Sent. Waiting for the restaurant', 'CONFIRMED': 'The restaurant has your order', 'COMPLETED': 'Enjoy your meal'};

String _time(DateTime t) {
  final l = t.toLocal();
  final h = l.hour % 12 == 0 ? 12 : l.hour % 12;
  return '$h:${l.minute.toString().padLeft(2, '0')} ${l.hour < 12 ? 'am' : 'pm'}';
}

/// One order as its customer follows it: where it is, what is paid, and what they can do next.
class TrackingScreen extends StatelessWidget {
  const TrackingScreen({super.key, required this.api, required this.orderId});
  final ApiClient api;
  final String orderId;

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('Your order')),
    body: Live<Tracking>(
      every: const Duration(seconds: 10),
      refreshOn: (m) => m.type == 'order' || m.type == 'bill',
      load: () async => Tracking.from(await api.get('/orders/$orderId/tracking') as Json),
      builder: (context, t, reload) => _Body(api: api, t: t, reload: reload),
    ),
  );
}

class _Body extends StatefulWidget {
  const _Body({required this.api, required this.t, required this.reload});
  final ApiClient api;
  final Tracking t;
  final Future<void> Function() reload;

  @override
  State<_Body> createState() => _BodyState();
}

class _BodyState extends State<_Body> with WidgetsBindingObserver {
  String? _problem;
  bool _busy = false;
  bool _paying = false;
  String _payKey = newKey();
  int _rating = 0;
  final _review = TextEditingController();

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _review.dispose();
    super.dispose();
  }

  // Back from Razorpay's page in the browser: look again. The order shows paid only once Razorpay's signed event arrives.
  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed && _paying) unawaited(widget.reload());
  }

  Future<void> _act(Future<void> Function() action) async {
    setState(() {
      _busy = true;
      _problem = null;
    });
    try {
      await action();
      await widget.reload();
    } on ApiException catch (e) {
      if (mounted) setState(() => _problem = e.message);
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _pay() => _act(() async {
    try {
      final p = await widget.api.post('/orders/${widget.t.id}/checkout', null, _payKey) as Json;
      _paying = true;
      if (!await openOutside(Uri.parse(p['url']! as String))) {
        throw const ApiException('NO_BROWSER', 'We could not open Razorpay. Check that a browser is installed.');
      }
    } on ApiException {
      _payKey = newKey();
      rethrow;
    }
  });

  @override
  Widget build(BuildContext context) {
    final t = widget.t;
    final text = Theme.of(context).textTheme;
    final scheme = Theme.of(context).colorScheme;
    final stopped = t.status == 'CANCELLED' || t.status == 'REJECTED';
    final waitingForRazorpay = t.due == 0 && t.paid < t.total && !stopped;
    return ListView(
      padding: const EdgeInsets.all(Tokens.spaceMd),
      children: [
        Text('${t.restaurant}, ${t.branch}${t.table == null ? '' : ', table ${t.table}'}', style: text.bodyMedium),
        Semantics(header: true, child: Text('Order ${t.number}', style: text.headlineSmall)),
        const SizedBox(height: Tokens.spaceMd),
        Semantics(
          liveRegion: true,
          child: Card(
            child: Padding(
              padding: const EdgeInsets.all(Tokens.spaceMd),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(_headline[t.status] ?? statusWords[t.status] ?? t.status, style: text.titleLarge),
                  if (t.reason != null) Text(t.reason!),
                  if (t.promisedAt != null && !t.ended) Text('Expected by ${_time(t.promisedAt!)}'),
                  if (t.partner != null && t.status == 'OUT_FOR_DELIVERY') Text('With ${t.partner}'),
                ],
              ),
            ),
          ),
        ),
        if (!stopped)
          for (final s in t.steps) Text('${statusWords[s.status] ?? s.status} at ${_time(s.at)}', style: text.bodySmall),
        const Divider(height: Tokens.spaceLg),
        for (final l in t.lines)
          Row(
            children: [
              Expanded(child: Text('${l.quantity} × ${l.name}')),
              Text(formatMoney(l.total)),
            ],
          ),
        const SizedBox(height: Tokens.spaceSm),
        Row(
          children: [
            Expanded(child: Text('Total', style: text.titleMedium)),
            Text(formatMoney(t.total), style: text.titleMedium),
          ],
        ),
        if (t.paid > 0)
          Row(
            children: [
              const Expanded(child: Text('Paid')),
              Text(formatMoney(t.paid)),
            ],
          ),
        if (t.due > 0 && !stopped)
          Row(
            children: [
              const Expanded(child: Text('To pay')),
              Text(formatMoney(t.due)),
            ],
          ),
        if (waitingForRazorpay)
          const Padding(
            padding: EdgeInsets.only(top: Tokens.spaceSm),
            child: Text('Waiting for Razorpay to confirm your payment.'),
          ),
        if (_problem != null)
          Padding(
            padding: const EdgeInsets.only(top: Tokens.spaceSm),
            child: Text(_problem!, style: TextStyle(color: scheme.error)),
          ),
        const SizedBox(height: Tokens.spaceMd),
        if (t.canPayOnline) FilledButton(onPressed: _busy ? null : _pay, child: Text('Pay ${formatMoney(t.due)} online')),
        if (t.canCancel)
          OutlinedButton(onPressed: _busy ? null : () => _act(() => widget.api.post('/orders/${t.id}/transitions', {'to': 'CANCELLED', 'version': t.version})), child: const Text('Cancel this order')),
        if (t.canReview) ...[
          const Divider(height: Tokens.spaceLg),
          Semantics(header: true, child: Text('How was it?', style: text.titleMedium)),
          Row(
            children: [
              for (var n = 1; n <= 5; n++)
                IconButton(
                  tooltip: '$n ${n == 1 ? 'star' : 'stars'}',
                  isSelected: n <= _rating,
                  onPressed: () => setState(() => _rating = n),
                  icon: Icon(n <= _rating ? Icons.star : Icons.star_border, semanticLabel: '$n ${n == 1 ? 'star' : 'stars'}'),
                ),
            ],
          ),
          TextField(
            controller: _review,
            maxLength: 1000,
            maxLines: 3,
            decoration: const InputDecoration(labelText: 'Tell others (optional)', helperText: 'Your first name is shown with it.'),
          ),
          FilledButton(
            onPressed: _busy || _rating == 0 ? null : () => _act(() => widget.api.post('/orders/${t.id}/review', {'rating': _rating, if (_review.text.trim().isNotEmpty) 'body': _review.text.trim()})),
            child: const Text('Post review'),
          ),
        ],
        if (t.review != null) ...[const Divider(height: Tokens.spaceLg), Text('Your review: ${t.review!.rating} out of 5', style: text.titleMedium), if (t.review!.body != null) Text(t.review!.body!)],
      ],
    );
  }
}
