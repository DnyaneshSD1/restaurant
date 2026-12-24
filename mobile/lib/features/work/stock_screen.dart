import 'package:material_ui/material_ui.dart';

import '../../core/api/api_client.dart';
import '../../core/money.dart';
import '../../core/theme/tokens.dart';
import 'live.dart';
import 'models.dart';
import 'work_screen.dart';

/// What a branch holds, for a quick look in the store room, with counts and waste recorded on the spot.
class StockScreen extends StatelessWidget {
  const StockScreen({super.key, required this.job, required this.branchId});

  final Job job;
  final String branchId;

  @override
  Widget build(BuildContext context) => Live<List<StockRow>>(
    load: () async => StockRow.all(await job.api.get('/branches/$branchId/stock')),
    builder: (context, rows, reload) {
      final c = Theme.of(context).brightness == Brightness.dark ? AppColors.dark : AppColors.light;
      if (rows.isEmpty)
        return const Center(
          child: Padding(padding: EdgeInsets.all(Tokens.spaceLg), child: Text('No ingredients yet. Add them on the website.')),
        );
      return RefreshIndicator(
        onRefresh: reload,
        child: ListView(
          children: [
            Padding(
              padding: const EdgeInsets.all(Tokens.spaceMd),
              child: Text('Worth ${formatMoney(rows.fold(0, (s, r) => s + r.value))} at cost', style: const TextStyle(fontWeight: FontWeight.w600)),
            ),
            for (final r in rows)
              ListTile(
                title: Text.rich(
                  TextSpan(
                    children: [
                      TextSpan(
                        text: r.name,
                        style: const TextStyle(fontWeight: FontWeight.w600),
                      ),
                      if (r.low)
                        TextSpan(
                          text: '  Low',
                          style: TextStyle(color: c.danger, fontWeight: FontWeight.w700),
                        ),
                    ],
                  ),
                ),
                subtitle: r.reorderLevel == null ? null : Text('Reorder at ${amount(r.reorderLevel!, r.unit)}'),
                trailing: Text(
                  amount(r.quantity, r.unit),
                  style: TextStyle(fontSize: Tokens.textLarge, fontWeight: FontWeight.w700, color: r.quantity < 0 ? c.danger : null),
                ),
                onTap: job.can('inventory.adjust')
                    ? () async {
                        final saved = await showDialog<bool>(
                          context: context,
                          builder: (_) => _Change(job: job, branchId: branchId, row: r),
                        );
                        if (saved ?? false) await reload();
                      }
                    : null,
              ),
          ],
        ),
      );
    },
  );
}

class _Change extends StatefulWidget {
  const _Change({required this.job, required this.branchId, required this.row});

  final Job job;
  final String branchId;
  final StockRow row;

  @override
  State<_Change> createState() => _ChangeState();
}

class _ChangeState extends State<_Change> {
  final _amount = TextEditingController();
  final _reason = TextEditingController();
  final _key = newKey();
  String _kind = 'WASTE';
  bool _less = true;
  late String _unit = unitsFor[widget.row.unit]!.first.$1;
  String? _problem;
  bool _busy = false;

  double? get _value => double.tryParse(_amount.text.trim());

  @override
  void dispose() {
    _amount.dispose();
    _reason.dispose();
    super.dispose();
  }

  Future<void> _save() async {
    setState(() => _busy = true);
    try {
      final q = _value!;
      await widget.job.api.post('/stock-movements', {
        'branchId': widget.branchId,
        'ingredientId': widget.row.ingredientId,
        'kind': _kind,
        'unit': _unit,
        'reason': _reason.text.trim(),
        'quantity': _kind == 'ADJUST' && _less ? -q : q,
      }, _key);
      if (mounted) Navigator.pop(context, true);
    } on ApiException catch (e) {
      setState(() {
        _problem = e.message;
        _busy = false;
      });
    }
  }

  @override
  Widget build(BuildContext context) {
    final valid = (_value ?? 0) > 0 && _reason.text.trim().isNotEmpty;
    return AlertDialog(
      title: Text(widget.row.name),
      content: SingleChildScrollView(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.stretch,
          spacing: Tokens.spaceSm,
          children: [
            Text('The books say ${amount(widget.row.quantity, widget.row.unit)}.'),
            SegmentedButton<String>(
              segments: const [
                ButtonSegment(value: 'WASTE', label: Text('Waste')),
                ButtonSegment(value: 'ADJUST', label: Text('Count')),
              ],
              selected: {_kind},
              onSelectionChanged: (s) => setState(() => _kind = s.first),
            ),
            if (_kind == 'ADJUST')
              SegmentedButton<bool>(
                segments: const [
                  ButtonSegment(value: true, label: Text('Less')),
                  ButtonSegment(value: false, label: Text('More')),
                ],
                selected: {_less},
                onSelectionChanged: (s) => setState(() => _less = s.first),
              ),
            Row(
              spacing: Tokens.spaceSm,
              children: [
                Expanded(
                  child: TextField(
                    controller: _amount,
                    keyboardType: const TextInputType.numberWithOptions(decimal: true),
                    decoration: InputDecoration(labelText: _kind == 'WASTE' ? 'How much' : 'By how much'),
                    onChanged: (_) => setState(() {}),
                  ),
                ),
                DropdownButton<String>(
                  value: _unit,
                  items: [for (final u in unitsFor[widget.row.unit]!) DropdownMenuItem(value: u.$1, child: Text(u.$2))],
                  onChanged: (u) => setState(() => _unit = u ?? _unit),
                ),
              ],
            ),
            TextField(
              controller: _reason,
              maxLength: 300,
              decoration: const InputDecoration(labelText: 'Reason', helperText: 'Kept in the audit log'),
              onChanged: (_) => setState(() {}),
            ),
            if (_problem != null) Text(_problem!, style: TextStyle(color: Theme.of(context).colorScheme.error)),
          ],
        ),
      ),
      actions: [
        TextButton(onPressed: () => Navigator.pop(context, false), child: const Text('Cancel')),
        FilledButton(onPressed: valid && !_busy ? _save : null, child: const Text('Save')),
      ],
    );
  }
}
