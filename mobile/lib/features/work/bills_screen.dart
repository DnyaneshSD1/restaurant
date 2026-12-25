import 'dart:math';

import 'package:flutter/services.dart';
import 'package:material_ui/material_ui.dart';

import '../../core/api/api_client.dart';
import '../../core/money.dart';
import '../../core/theme/tokens.dart';
import 'live.dart';
import 'work_screen.dart';

/// An open bill as the till sees it.
class OpenBill {
  OpenBill.from(Json j)
    : id = j['id']! as String,
      label = j['label']! as String,
      total = j['total']! as int,
      due = j['due']! as int,
      paid = (j['paid'] as int?) ?? 0,
      pending = (j['pending'] as int?) ?? 0;

  final String id;
  final String label;
  final int total;
  final int due;
  final int paid;
  final int pending;

  static List<OpenBill> all(Object? data) => (data! as List<Object?>).cast<Json>().map(OpenBill.from).toList();
}

const methods = {
  'CASH': 'Cash, into the register',
  'UPI': 'UPI to our own code',
  'DEBIT_CARD': 'Debit card on the machine',
  'CREDIT_CARD': 'Credit card on the machine',
  'PAYMENT_LINK': 'Payment link',
};

String _key() {
  final r = Random.secure();
  String hex(int n) => List.generate(n, (_) => r.nextInt(16).toRadixString(16)).join();
  return '${hex(8)}-${hex(4)}-4${hex(3)}-${(8 + r.nextInt(4)).toRadixString(16)}${hex(3)}-${hex(12)}';
}

/// Open bills at the branch, for taking payments at the table. Elite only; the server checks again.
class BillsScreen extends StatelessWidget {
  const BillsScreen({super.key, required this.job, required this.branchId});

  final Job job;
  final String branchId;

  @override
  Widget build(BuildContext context) => Live<List<OpenBill>>(
    every: const Duration(seconds: 15),
    refreshOn: (m) => m.type == 'bill',
    load: () async => OpenBill.all(await job.api.get('/bills?status=OPEN&limit=100&branchId=$branchId')),
    builder: (context, bills, reload) => RefreshIndicator(
      onRefresh: reload,
      child: ListView(
        padding: const EdgeInsets.all(Tokens.spaceMd),
        children: [
          if (bills.isEmpty) const Padding(padding: EdgeInsets.all(Tokens.spaceMd), child: Text('No open bills. Bills made at the till appear here.')),
          for (final b in bills)
            Card(
              child: ListTile(
                minTileHeight: 64,
                title: Text(b.label, style: const TextStyle(fontWeight: FontWeight.w700)),
                subtitle: Text(
                  b.pending > 0
                      ? 'Waiting for a payment link of ${formatMoney(b.pending)}'
                      : b.paid > 0
                      ? '${formatMoney(b.paid)} paid, ${formatMoney(b.due)} left'
                      : 'Not paid',
                ),
                trailing: b.due > 0 && job.can('payment.collect')
                    ? FilledButton(
                        onPressed: () async {
                          await showModalBottomSheet<void>(
                            context: context,
                            isScrollControlled: true,
                            builder: (_) => TakePayment(job: job, bill: b),
                          );
                          await reload();
                        },
                        child: Text('Take ${formatMoney(b.due)}', semanticsLabel: 'Take payment for ${b.label}'),
                      )
                    : Text(formatMoney(b.total)),
              ),
            ),
        ],
      ),
    ),
  );
}

/// One payment on a bill: at the counter, or a link that Razorpay confirms.
class TakePayment extends StatefulWidget {
  const TakePayment({super.key, required this.job, required this.bill});

  final Job job;
  final OpenBill bill;

  @override
  State<TakePayment> createState() => _TakePaymentState();
}

class _TakePaymentState extends State<TakePayment> {
  String _method = 'CASH';
  late final _amount = TextEditingController(text: _rupees(widget.bill.due));
  final _phone = TextEditingController();
  // One key per attempt, kept if the same tap is retried after a lost reply.
  String _attempt = _key();
  bool _busy = false;
  String? _error;
  Json? _done;

  static String _rupees(int paise) => paise % 100 == 0 ? '${paise ~/ 100}' : (paise / 100).toStringAsFixed(2);

  int? get _paise {
    final v = double.tryParse(_amount.text.trim());
    return v == null ? null : (v * 100).round();
  }

  String get _digits => _phone.text.replaceAll(RegExp(r'\D'), '').replaceFirst(RegExp(r'^91(?=\d{10}$)'), '');

  Future<void> _take() async {
    final amount = _paise;
    if (amount == null || amount <= 0 || amount > widget.bill.due) {
      setState(() => _error = 'Enter up to ${formatMoney(widget.bill.due)}.');
      return;
    }
    if (_method == 'PAYMENT_LINK' && _digits.isNotEmpty && !RegExp(r'^[6-9]\d{9}$').hasMatch(_digits)) {
      setState(() => _error = 'Enter a 10-digit Indian mobile number.');
      return;
    }
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      final body = <String, Object?>{'method': _method, 'amount': amount, if (_method == 'PAYMENT_LINK' && _digits.isNotEmpty) 'guestPhone': '+91$_digits'};
      final p = await widget.job.api.post('/bills/${widget.bill.id}/payments', body, _attempt) as Json;
      setState(() => _done = p);
    } on ApiException catch (e) {
      setState(() => _error = e.message);
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final done = _done;
    return Padding(
      padding: EdgeInsets.fromLTRB(Tokens.spaceMd, Tokens.spaceMd, Tokens.spaceMd, Tokens.spaceMd + MediaQuery.viewInsetsOf(context).bottom),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.stretch,
        spacing: Tokens.spaceMd,
        children: [
          Text(
            'Payment for ${widget.bill.label}',
            style: const TextStyle(fontSize: Tokens.textLarge, fontWeight: FontWeight.w700),
          ),
          if (done == null) ...[
            DropdownButtonFormField<String>(
              initialValue: _method,
              decoration: const InputDecoration(labelText: 'How it is paid'),
              items: [for (final e in methods.entries) DropdownMenuItem(value: e.key, child: Text(e.value))],
              onChanged: (m) => setState(() {
                _method = m ?? _method;
                _attempt = _key();
              }),
            ),
            TextField(
              controller: _amount,
              keyboardType: const TextInputType.numberWithOptions(decimal: true),
              decoration: InputDecoration(labelText: 'Rupees', helperText: '${formatMoney(widget.bill.due)} is left to pay'),
              onChanged: (_) => _attempt = _key(),
            ),
            if (_method == 'PAYMENT_LINK')
              TextField(
                controller: _phone,
                keyboardType: TextInputType.phone,
                decoration: const InputDecoration(labelText: "Guest's mobile number", helperText: 'Optional. Razorpay texts the link to it.'),
              ),
            if (_error != null) Text(_error!, style: TextStyle(color: Theme.of(context).colorScheme.error)),
            FilledButton(onPressed: _busy ? null : _take, child: Text(_method == 'PAYMENT_LINK' ? 'Make payment link' : 'Record payment')),
          ] else ...[
            if (done['status'] == 'PENDING') ...[
              Text('Payment link ready for ${formatMoney(done['amount']! as int)}. The bill settles when Razorpay confirms it.'),
              if (done['linkUrl'] case final String url) ...[
                SelectableText(url),
                OutlinedButton(
                  onPressed: () async {
                    await Clipboard.setData(ClipboardData(text: url));
                    if (context.mounted) ScaffoldMessenger.of(context).showSnackBar(const SnackBar(content: Text('Link copied')));
                  },
                  child: const Text('Copy link'),
                ),
              ],
            ] else
              Text('${methods[done['method']]?.split(',').first ?? done['method']} payment of ${formatMoney(done['amount']! as int)} taken.'),
            FilledButton(onPressed: () => Navigator.of(context).pop(), child: const Text('Done')),
          ],
        ],
      ),
    );
  }

  @override
  void dispose() {
    _amount.dispose();
    _phone.dispose();
    super.dispose();
  }
}
