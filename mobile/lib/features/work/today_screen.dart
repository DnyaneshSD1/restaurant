import 'package:material_ui/material_ui.dart';

import '../../core/api/api_client.dart';
import '../../core/money.dart';
import '../../core/theme/tokens.dart';
import 'live.dart';
import 'models.dart';
import 'work_screen.dart';

/// Today at one branch, for a manager on the floor: sales against yesterday, orders, best sellers, money taken and low stock.
/// Figures are live from the server; the website has longer periods and reports.
class TodayScreen extends StatelessWidget {
  const TodayScreen({super.key, required this.job, required this.branchId});

  final Job job;
  final String branchId;

  static const methods = {
    'CASH': 'Cash',
    'UPI': 'UPI',
    'CREDIT_CARD': 'Credit card',
    'DEBIT_CARD': 'Debit card',
    'NET_BANKING': 'Net banking',
    'WALLET': 'Wallet',
    'PAYMENT_LINK': 'Payment link',
    'ONLINE': 'Online',
  };

  /// "+12% on yesterday", or a plain note when yesterday had no sales.
  static String compared(int now, int before) {
    if (before == 0) return 'No sales yesterday to compare with';
    final p = ((now - before) * 100 / before).round();
    return '${p > 0 ? '+' : ''}$p% on yesterday';
  }

  @override
  Widget build(BuildContext context) => Live<Json>(
    every: const Duration(seconds: 60),
    refreshOn: (m) => m.type == 'order' || m.type == 'bill',
    load: () async => await job.api.get('/dashboard?branchId=$branchId') as Json,
    builder: (context, d, reload) {
      final previous = d['previous']! as Json;
      final best = (d['bestSellers']! as List<Object?>).cast<Json>();
      final payments = (d['payments']! as List<Object?>).cast<Json>();
      final low = (d['lowStock'] as List<Object?>?)?.cast<Json>();
      final heading = Theme.of(context).textTheme.titleMedium?.copyWith(fontWeight: FontWeight.w700);
      return RefreshIndicator(
        onRefresh: reload,
        child: ListView(
          padding: const EdgeInsets.all(Tokens.spaceMd),
          children: [
            Wrap(
              spacing: Tokens.spaceSm,
              runSpacing: Tokens.spaceSm,
              children: [
                _Figure(label: 'Sales today', value: formatMoney(d['sales']! as int), note: compared(d['sales']! as int, previous['sales']! as int)),
                _Figure(label: 'Paid', value: formatMoney(d['paid']! as int), note: '${d['bills']} ${d['bills'] == 1 ? 'bill' : 'bills'} settled'),
                _Figure(label: 'Orders', value: '${d['orders']}', note: '${d['pending']} open, ${d['completed']} done, ${d['cancelled']} cancelled'),
                _Figure(label: 'Average order', value: formatMoney(d['averageOrder']! as int), note: 'Yesterday ${formatMoney(previous['averageOrder']! as int)}'),
              ],
            ),
            const SizedBox(height: Tokens.spaceLg),
            Text('Best sellers', style: heading),
            if (best.isEmpty)
              const Padding(
                padding: EdgeInsets.symmetric(vertical: Tokens.spaceSm),
                child: Text('Nothing sold yet today.'),
              ),
            for (final (i, b) in best.indexed)
              ListTile(
                contentPadding: EdgeInsets.zero,
                title: Text('${i + 1}. ${b['name']}'),
                trailing: Text('${b['quantity']} sold', style: const TextStyle(fontWeight: FontWeight.w600)),
              ),
            const SizedBox(height: Tokens.spaceMd),
            Text('Money taken', style: heading),
            if (payments.isEmpty)
              const Padding(
                padding: EdgeInsets.symmetric(vertical: Tokens.spaceSm),
                child: Text('No payments recorded yet today.'),
              ),
            for (final p in payments)
              ListTile(
                contentPadding: EdgeInsets.zero,
                title: Text(methods[p['method']] ?? '${p['method']}'),
                subtitle: Text('${p['payments']} ${p['payments'] == 1 ? 'payment' : 'payments'}'),
                trailing: Text(formatMoney(p['amount']! as int), style: const TextStyle(fontWeight: FontWeight.w600)),
              ),
            if (low != null) ...[
              const SizedBox(height: Tokens.spaceMd),
              Text('Low stock', style: heading),
              if (low.isEmpty)
                const Padding(
                  padding: EdgeInsets.symmetric(vertical: Tokens.spaceSm),
                  child: Text('Nothing is below its reorder level.'),
                ),
              for (final s in low) ListTile(contentPadding: EdgeInsets.zero, title: Text('${s['name']}'), trailing: Text(amount((s['quantity']! as num).toDouble(), s['unit']! as String))),
            ],
            const SizedBox(height: Tokens.spaceLg),
            Text(
              'Sales are what customers were charged on orders that still stand, GST and delivery included. Longer periods and reports are on the website.',
              style: TextStyle(color: Theme.of(context).colorScheme.onSurfaceVariant),
            ),
          ],
        ),
      );
    },
  );
}

class _Figure extends StatelessWidget {
  const _Figure({required this.label, required this.value, required this.note});

  final String label;
  final String value;
  final String note;

  @override
  Widget build(BuildContext context) => ConstrainedBox(
    constraints: const BoxConstraints(minWidth: 160, maxWidth: 260),
    child: Card(
      margin: EdgeInsets.zero,
      child: Padding(
        padding: const EdgeInsets.all(Tokens.spaceMd),
        child: Semantics(
          container: true,
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            spacing: Tokens.spaceXs,
            children: [
              Text(label),
              Text(
                value,
                style: const TextStyle(fontSize: Tokens.textLarge, fontWeight: FontWeight.w700),
              ),
              Text(note, style: TextStyle(color: Theme.of(context).colorScheme.onSurfaceVariant)),
            ],
          ),
        ),
      ),
    ),
  );
}
