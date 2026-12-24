import 'package:material_ui/material_ui.dart';
import 'package:url_launcher/url_launcher.dart';

import '../../core/api/api_client.dart';
import '../../core/money.dart';
import '../../core/theme/tokens.dart';
import 'live.dart';
import 'models.dart';
import 'work_screen.dart';

/// Opens a phone call or the map app. Tests swap it for a fake.
@visibleForTesting
Future<bool> Function(Uri) openLink = (uri) => launchUrl(uri, mode: LaunchMode.externalApplication);

const _moves = {'OUT_FOR_DELIVERY': 'Picked up', 'DELIVERED': 'Delivered'};

/// The rider's own deliveries: where to go, whom to call, what to collect.
class DeliveriesScreen extends StatelessWidget {
  const DeliveriesScreen({super.key, required this.job});

  final Job job;

  @override
  Widget build(BuildContext context) => Live<List<Delivery>>(
    every: const Duration(seconds: 15),
    refreshOn: (m) => m.type == 'order' || m.type == 'bill',
    load: () async => Delivery.all(await job.api.get('/deliveries/mine')),
    builder: (context, list, reload) => RefreshIndicator(
      onRefresh: reload,
      child: ListView(
        padding: const EdgeInsets.all(Tokens.spaceMd),
        children: [
          if (list.isEmpty) const Padding(padding: EdgeInsets.all(Tokens.spaceMd), child: Text('Nothing to deliver right now. New ones appear here, and the bell tells you.')),
          for (final d in list)
            Padding(
              padding: const EdgeInsets.only(bottom: Tokens.spaceMd),
              child: DeliveryCard(key: ValueKey(d.orderId), job: job, delivery: d, onChanged: reload),
            ),
        ],
      ),
    ),
  );
}

class DeliveryCard extends StatefulWidget {
  const DeliveryCard({super.key, required this.job, required this.delivery, required this.onChanged});

  final Job job;
  final Delivery delivery;
  final Future<void> Function() onChanged;

  @override
  State<DeliveryCard> createState() => _DeliveryCardState();
}

class _DeliveryCardState extends State<DeliveryCard> {
  bool _busy = false;

  Future<void> _move(String to) async {
    setState(() => _busy = true);
    try {
      await widget.job.api.post('/orders/${widget.delivery.orderId}/transitions', {'to': to, 'version': widget.delivery.version});
    } on ApiException catch (e) {
      if (mounted) showProblem(context, e.message);
    }
    await widget.onChanged();
    if (mounted) setState(() => _busy = false);
  }

  Future<void> _open(Uri uri) async {
    if (!await openLink(uri) && mounted) showProblem(context, 'This phone cannot open that.');
  }

  @override
  Widget build(BuildContext context) {
    final d = widget.delivery;
    final c = Theme.of(context).brightness == Brightness.dark ? AppColors.dark : AppColors.light;
    final map = Uri.https('www.google.com', '/maps/search/', {
      'api': '1',
      'query': [d.street, d.town].where((s) => s.isNotEmpty).join(', '),
    });
    return Card(
      margin: EdgeInsets.zero,
      child: Padding(
        padding: const EdgeInsets.all(Tokens.spaceMd),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          spacing: Tokens.spaceSm,
          children: [
            Wrap(
              alignment: WrapAlignment.spaceBetween,
              spacing: 12,
              children: [
                Text(
                  '${d.number}${d.zone == null ? '' : ' · ${d.zone}'}',
                  style: const TextStyle(fontSize: Tokens.textLarge, fontWeight: FontWeight.w700),
                ),
                Text(statusWords[d.status] ?? d.status, style: const TextStyle(fontWeight: FontWeight.w600)),
              ],
            ),
            Text(d.customerName, style: const TextStyle(fontWeight: FontWeight.w600)),
            Text(d.street),
            Text(d.town),
            if (d.landmark != null) Text('Landmark: ${d.landmark}'),
            Text(d.items.join(', ')),
            if (d.notes != null) Text('Note: ${d.notes}', style: const TextStyle(fontWeight: FontWeight.w600)),
            Text(
              d.cashToCollect > 0 ? 'Collect ${formatMoney(d.cashToCollect)}' : 'Paid, ${formatMoney(d.total)}',
              style: TextStyle(fontSize: Tokens.textLarge, fontWeight: FontWeight.w700, color: d.cashToCollect > 0 ? c.danger : null),
            ),
            if (d.promisedAt != null) Text('Promised by ${TimeOfDay.fromDateTime(d.promisedAt!.toLocal()).format(context)}'),
            Wrap(
              spacing: Tokens.spaceSm,
              runSpacing: Tokens.spaceSm,
              children: [
                OutlinedButton.icon(
                  onPressed: () => _open(Uri(scheme: 'tel', path: d.phone)),
                  icon: const Icon(Icons.call),
                  label: Text('Call', semanticsLabel: 'Call ${d.customerName}'),
                ),
                OutlinedButton.icon(onPressed: () => _open(map), icon: const Icon(Icons.map_outlined), label: const Text('Map')),
                for (final to in d.next)
                  if (_moves.containsKey(to)) FilledButton(onPressed: _busy ? null : () => _move(to), child: Text(_moves[to]!)),
              ],
            ),
          ],
        ),
      ),
    );
  }
}
