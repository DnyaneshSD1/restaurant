import 'dart:async';

import 'package:material_ui/material_ui.dart';

import '../../core/api/api_client.dart';
import '../../core/theme/tokens.dart';
import 'live.dart';
import 'models.dart';
import 'order_list.dart';
import 'work_screen.dart';

const _kitchenMoves = {'ACCEPTED': 'Accept', 'PREPARING': 'Start cooking', 'READY': 'Order ready', 'REJECTED': 'Reject'};
const _words = {'CONFIRMED': 'New', 'ACCEPTED': 'Accepted', 'PREPARING': 'Preparing', 'READY': 'Ready'};

/// A ticket older than this is shown as late.
const lateAfter = Duration(minutes: 20);

/// The kitchen display for a phone or tablet: rush orders first, then the oldest. Tapping a dish starts it, then marks it done.
class KitchenScreen extends StatelessWidget {
  const KitchenScreen({super.key, required this.job, required this.branchId});

  final Job job;
  final String branchId;

  @override
  Widget build(BuildContext context) => Live<List<Ticket>>(
    every: const Duration(seconds: 5),
    refreshOn: (m) => m.type == 'order',
    load: () async => Ticket.all(await job.api.get('/kitchen/tickets?branchId=$branchId')),
    builder: (context, tickets, reload) => RefreshIndicator(
      onRefresh: reload,
      child: ListView(
        padding: const EdgeInsets.all(Tokens.spaceMd),
        children: [
          if (tickets.isEmpty) const Padding(padding: EdgeInsets.all(Tokens.spaceMd), child: Text('No orders for the kitchen. New ones appear here by themselves.')),
          for (final t in tickets)
            Padding(
              padding: const EdgeInsets.only(bottom: Tokens.spaceMd),
              child: TicketCard(key: ValueKey(t.orderId), job: job, ticket: t, onChanged: reload),
            ),
        ],
      ),
    ),
  );
}

class TicketCard extends StatefulWidget {
  const TicketCard({super.key, required this.job, required this.ticket, required this.onChanged, this.now});

  final Job job;
  final Ticket ticket;
  final Future<void> Function() onChanged;
  final DateTime? now;

  @override
  State<TicketCard> createState() => _TicketCardState();
}

class _TicketCardState extends State<TicketCard> {
  bool _busy = false;
  Timer? _tick;

  @override
  void initState() {
    super.initState();
    // The minutes count up while the ticket waits.
    _tick = Timer.periodic(const Duration(seconds: 30), (_) => setState(() {}));
  }

  @override
  void dispose() {
    _tick?.cancel();
    super.dispose();
  }

  Future<void> _act(Future<Object?> Function() call) async {
    setState(() => _busy = true);
    try {
      await call();
    } on ApiException catch (e) {
      if (mounted) showProblem(context, e.message);
    }
    await widget.onChanged();
    if (mounted) setState(() => _busy = false);
  }

  Future<void> _move(String to) async {
    String? reason;
    if (to == 'REJECTED') {
      reason = await askReason(context, title: 'Reject ${widget.ticket.place}, order ${widget.ticket.number}?', label: 'Reject order');
      if (reason == null) return;
    }
    await _act(() => widget.job.api.post('/orders/${widget.ticket.orderId}/transitions', {'to': to, 'version': widget.ticket.version, 'reason': ?reason}));
  }

  @override
  Widget build(BuildContext context) {
    final t = widget.ticket;
    final c = Theme.of(context).brightness == Brightness.dark ? AppColors.dark : AppColors.light;
    final (band, ink) = switch (t.status) {
      'CONFIRMED' => (c.newOrder, c.onNewOrder),
      'ACCEPTED' => (c.accepted, c.onAccepted),
      'PREPARING' => (c.preparing, c.onPreparing),
      _ => (c.ready, c.onReady),
    };
    final waited = (widget.now ?? DateTime.now()).difference(t.placedAt);
    final late = waited >= lateAfter && t.status != 'READY';
    final cooking = t.status == 'ACCEPTED' || t.status == 'PREPARING';
    final mayPrep = widget.job.can('kitchen.advance') && cooking;
    final moves = [
      for (final to in t.next)
        if (_kitchenMoves.containsKey(to)) to,
    ];
    return Card(
      margin: EdgeInsets.zero,
      clipBehavior: Clip.antiAlias,
      shape: RoundedRectangleBorder(
        borderRadius: BorderRadius.circular(Tokens.radiusCard),
        side: BorderSide(color: t.rush ? c.danger : c.line, width: t.rush ? 4 : 1),
      ),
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
                  Text(
                    t.place,
                    style: TextStyle(fontSize: Tokens.textTicket, fontWeight: FontWeight.w700, color: ink),
                  ),
                  Text(
                    _words[t.status] ?? t.status,
                    style: TextStyle(fontSize: Tokens.textLarge, fontWeight: FontWeight.w600, color: ink),
                  ),
                ],
              ),
            ),
          ),
          Padding(
            padding: const EdgeInsets.fromLTRB(Tokens.spaceMd, Tokens.spaceSm, Tokens.spaceMd, 0),
            child: Wrap(
              alignment: WrapAlignment.spaceBetween,
              spacing: 12,
              children: [
                Text(t.number),
                Text.rich(
                  TextSpan(
                    children: [
                      if (t.rush)
                        TextSpan(
                          text: 'Rush  ',
                          style: TextStyle(color: c.danger, fontWeight: FontWeight.w700),
                        ),
                      TextSpan(
                        text: '${waited.inMinutes} min${late ? ' (late)' : ''}',
                        style: TextStyle(fontWeight: FontWeight.w700, color: late ? c.danger : null),
                      ),
                    ],
                  ),
                ),
              ],
            ),
          ),
          if (t.notes != null)
            Padding(
              padding: const EdgeInsets.fromLTRB(Tokens.spaceMd, Tokens.spaceSm, Tokens.spaceMd, 0),
              child: Text(
                'Note: ${t.notes}',
                style: TextStyle(color: c.danger, fontWeight: FontWeight.w600),
              ),
            ),
          for (final l in t.lines)
            ListTile(
              enabled: !_busy,
              title: Text(
                '${l.quantity} × ${l.name}',
                style: TextStyle(fontSize: Tokens.textLarge, decoration: l.prep == 'PREPARED' ? TextDecoration.lineThrough : null),
              ),
              subtitle: (l.choices.isEmpty && l.note == null)
                  ? null
                  : Text(
                      [...l.choices, ?l.note].join('\n'),
                      style: TextStyle(color: l.note != null ? c.danger : null, fontWeight: l.note != null ? FontWeight.w600 : null),
                    ),
              trailing: Text(switch (l.prep) {
                'PREPARED' => 'Done',
                'PREPARING' => 'Cooking',
                _ => '',
              }, style: const TextStyle(fontWeight: FontWeight.w600)),
              onTap: mayPrep && l.prep != 'PREPARED' && l.prep != 'CANCELLED'
                  ? () => _act(() => widget.job.api.post('/kitchen/lines/${l.id}/prep', {'prep': l.prep == 'PREPARING' ? 'PREPARED' : 'PREPARING'}))
                  : null,
            ),
          if (moves.isNotEmpty)
            Padding(
              padding: const EdgeInsets.all(Tokens.spaceMd),
              child: Row(
                spacing: Tokens.spaceSm,
                children: [
                  for (final to in moves)
                    if (to == 'REJECTED')
                      OutlinedButton(onPressed: _busy ? null : () => _move(to), child: Text(_kitchenMoves[to]!))
                    else
                      Expanded(
                        child: FilledButton(
                          style: FilledButton.styleFrom(minimumSize: const Size.fromHeight(56)),
                          onPressed: _busy ? null : () => _move(to),
                          child: Text(_kitchenMoves[to]!, style: const TextStyle(fontSize: Tokens.textLarge)),
                        ),
                      ),
                ],
              ),
            ),
        ],
      ),
    );
  }
}
