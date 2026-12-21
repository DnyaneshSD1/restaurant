import 'package:material_ui/material_ui.dart';

import '../../core/api/api_client.dart';
import '../../core/money.dart';
import '../../core/theme/tokens.dart';
import 'live.dart';
import 'models.dart';
import 'take_order_screen.dart';
import 'work_screen.dart';

class OrderList extends StatelessWidget {
  const OrderList({super.key, required this.job, required this.branchId});

  final Job job;
  final String branchId;

  @override
  Widget build(BuildContext context) => Live<List<Order>>(
    every: const Duration(seconds: 5),
    refreshOn: (m) => m.type == 'order' || m.type == 'bill',
    load: () async => Order.all(await job.api.get('/orders?live=true&limit=100&branchId=$branchId')),
    builder: (context, orders, reload) => RefreshIndicator(
      onRefresh: reload,
      child: ListView(
        padding: const EdgeInsets.fromLTRB(Tokens.spaceMd, Tokens.spaceMd, Tokens.spaceMd, 96),
        children: [
          if (orders.isEmpty) const Text('No open orders. New ones appear here by themselves.'),
          for (final o in orders)
            Padding(
              padding: const EdgeInsets.only(bottom: Tokens.spaceMd),
              child: OrderCard(key: ValueKey(o.id), job: job, order: o, onChanged: reload),
            ),
        ],
      ),
    ),
  );
}

class OrderCard extends StatefulWidget {
  const OrderCard({super.key, required this.job, required this.order, required this.onChanged});

  final Job job;
  final Order order;
  final Future<void> Function() onChanged;

  @override
  State<OrderCard> createState() => _OrderCardState();
}

class _OrderCardState extends State<OrderCard> {
  bool _busy = false;

  Future<void> _move(String to) async {
    String? reason;
    if (to == 'CANCELLED' || to == 'REJECTED') {
      reason = await askReason(context, title: '${moveWords[to]} order ${widget.order.number}?', label: '${moveWords[to]} order');
      if (reason == null) return;
    }
    setState(() => _busy = true);
    try {
      await widget.job.api.post('/orders/${widget.order.id}/transitions', {'to': to, 'version': widget.order.version, 'reason': ?reason});
    } on ApiException catch (e) {
      if (mounted) showProblem(context, e.message);
    }
    await widget.onChanged();
    if (mounted) setState(() => _busy = false);
  }

  @override
  Widget build(BuildContext context) {
    final o = widget.order;
    final c = Theme.of(context).brightness == Brightness.dark ? AppColors.dark : AppColors.light;
    final (band, ink) = switch (o.status) {
      'CREATED' || 'CONFIRMED' => (c.newOrder, c.onNewOrder),
      'ACCEPTED' => (c.accepted, c.onAccepted),
      'PREPARING' => (c.preparing, c.onPreparing),
      'READY' => (c.ready, c.onReady),
      _ => (c.surface, c.ink),
    };
    final bold = TextStyle(fontWeight: FontWeight.w700, color: ink, fontSize: Tokens.textLarge);
    return Card(
      margin: EdgeInsets.zero,
      clipBehavior: Clip.antiAlias,
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          ColoredBox(
            color: band,
            child: Padding(
              padding: const EdgeInsets.symmetric(horizontal: Tokens.spaceMd, vertical: 12),
              child: Wrap(
                alignment: WrapAlignment.spaceBetween,
                spacing: 12,
                children: [
                  Text(o.place, style: bold),
                  Text(
                    statusWords[o.status] ?? o.status,
                    style: TextStyle(color: ink, fontWeight: FontWeight.w600),
                  ),
                ],
              ),
            ),
          ),
          Padding(
            padding: const EdgeInsets.all(Tokens.spaceMd),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              spacing: Tokens.spaceSm,
              children: [
                Text('${o.number}, ${TimeOfDay.fromDateTime(o.placedAt.toLocal()).format(context)}'),
                for (final l in o.lines)
                  Text.rich(
                    TextSpan(
                      children: [
                        TextSpan(
                          text: '${l.quantity} × ${l.name}',
                          style: const TextStyle(fontWeight: FontWeight.w600),
                        ),
                        if (l.choices.isNotEmpty) TextSpan(text: '\n${l.choices.join(', ')}'),
                        if (l.note != null)
                          TextSpan(
                            text: '\n${l.note}',
                            style: TextStyle(color: c.danger, fontWeight: FontWeight.w600),
                          ),
                      ],
                    ),
                  ),
                if (o.notes != null) Text('Note: ${o.notes}'),
                Text('Total with tax ${formatMoney(o.total)}', style: const TextStyle(fontWeight: FontWeight.w700)),
                Wrap(
                  spacing: Tokens.spaceSm,
                  runSpacing: Tokens.spaceSm,
                  children: [
                    for (final to in o.next)
                      if (to == 'CANCELLED' || to == 'REJECTED')
                        OutlinedButton(onPressed: _busy ? null : () => _move(to), child: Text(moveWords[to] ?? to))
                      else
                        FilledButton(onPressed: _busy ? null : () => _move(to), child: Text(moveWords[to] ?? to)),
                    if (o.takesMore && widget.job.can('order.create'))
                      OutlinedButton(
                        onPressed: () async {
                          await Navigator.of(context).push<void>(
                            MaterialPageRoute(
                              builder: (_) => TakeOrderScreen(job: widget.job, branchId: o.branchId, adding: o),
                            ),
                          );
                          await widget.onChanged();
                        },
                        child: const Text('Add items'),
                      ),
                  ],
                ),
              ],
            ),
          ),
        ],
      ),
    );
  }
}

/// Every risky action asks why; the reason goes to the audit log. Null when the person changed their mind.
Future<String?> askReason(BuildContext context, {required String title, required String label}) => showDialog<String>(
  context: context,
  builder: (_) => _ReasonDialog(title: title, label: label),
);

class _ReasonDialog extends StatefulWidget {
  const _ReasonDialog({required this.title, required this.label});

  final String title;
  final String label;

  @override
  State<_ReasonDialog> createState() => _ReasonDialogState();
}

class _ReasonDialogState extends State<_ReasonDialog> {
  final _reason = TextEditingController();

  @override
  void dispose() {
    _reason.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => AlertDialog(
    title: Text(widget.title),
    content: TextField(
      controller: _reason,
      autofocus: true,
      maxLength: 300,
      decoration: const InputDecoration(labelText: 'Reason', helperText: 'Kept in the audit log'),
      onChanged: (_) => setState(() {}),
    ),
    actions: [
      TextButton(onPressed: () => Navigator.pop(context), child: const Text('Keep the order')),
      FilledButton(onPressed: _reason.text.trim().length < 3 ? null : () => Navigator.pop(context, _reason.text.trim()), child: Text(widget.label)),
    ],
  );
}
