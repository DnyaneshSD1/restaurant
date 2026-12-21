import 'dart:async';

import 'package:material_ui/material_ui.dart';

import '../../core/api/api_client.dart';
import '../../core/money.dart';
import '../../core/theme/tokens.dart';
import 'live.dart';
import 'models.dart';
import 'work_screen.dart';

/// Pick dishes, check the server's total, send. With [adding], the dishes join an order the kitchen has not accepted.
class TakeOrderScreen extends StatefulWidget {
  const TakeOrderScreen({super.key, required this.job, required this.branchId, this.table, this.adding});

  final Job job;
  final String branchId;
  final DiningTable? table;
  final Order? adding;

  @override
  State<TakeOrderScreen> createState() => _TakeOrderScreenState();
}

class _TakeOrderScreenState extends State<TakeOrderScreen> {
  final _cart = <CartLine>[];

  String get _title => widget.adding != null
      ? 'Add to ${widget.adding!.place}'
      : widget.table == null
      ? 'Takeaway order'
      : 'Table ${widget.table!.label}';

  void _add(CartLine line) => setState(() {
    final same = _cart.where((l) => l.sameAs(line)).firstOrNull;
    same == null ? _cart.add(line) : same.quantity++;
  });

  Future<void> _tap(Dish dish) async {
    final line = dish.needsChoice ? await showModalBottomSheet<CartLine>(context: context, isScrollControlled: true, builder: (_) => _ChooseSheet(dish)) : CartLine(dish);
    if (line != null && mounted) _add(line);
  }

  Future<void> _review() async {
    final sent = await Navigator.of(context).push<bool>(
      MaterialPageRoute(
        builder: (_) => CartScreen(title: _title, cart: _cart, job: widget.job, branchId: widget.branchId, table: widget.table, adding: widget.adding),
      ),
    );
    if (!mounted) return;
    sent ?? false ? Navigator.pop(context) : setState(() {});
  }

  @override
  Widget build(BuildContext context) {
    final count = _cart.fold(0, (n, l) => n + l.quantity);
    return Scaffold(
      appBar: AppBar(title: Text(_title)),
      body: Live<List<MenuCategory>>(
        load: () async => MenuCategory.all(await widget.job.api.get('/branches/${widget.branchId}/menu')),
        builder: (context, menu, _) => menu.isEmpty
            ? const Center(child: Text('The menu is empty.'))
            : ListView(
                padding: const EdgeInsets.only(bottom: 96),
                children: [
                  for (final c in menu) ...[
                    Padding(
                      padding: const EdgeInsets.fromLTRB(Tokens.spaceMd, Tokens.spaceLg, Tokens.spaceMd, Tokens.spaceSm),
                      child: Semantics(header: true, child: Text(c.name, style: Theme.of(context).textTheme.titleLarge)),
                    ),
                    for (final d in c.items)
                      ListTile(
                        enabled: d.available,
                        title: Text(d.name),
                        subtitle: Text('${d.diet}, ${d.variants.isEmpty ? '' : 'from '}${formatMoney(d.price)}${d.available ? '' : ', sold out'}'),
                        trailing: switch (_cart.where((l) => l.dish.id == d.id).fold(0, (n, l) => n + l.quantity)) {
                          0 => const Icon(Icons.add),
                          final n => Text('$n', style: Theme.of(context).textTheme.titleLarge),
                        },
                        onTap: () => _tap(d),
                      ),
                  ],
                ],
              ),
      ),
      bottomNavigationBar: count == 0
          ? null
          : SafeArea(
              minimum: const EdgeInsets.all(Tokens.spaceMd),
              child: FilledButton(onPressed: _review, child: Text('Review $count ${count == 1 ? 'item' : 'items'}')),
            ),
    );
  }
}

class _ChooseSheet extends StatefulWidget {
  const _ChooseSheet(this.dish);
  final Dish dish;

  @override
  State<_ChooseSheet> createState() => _ChooseSheetState();
}

class _ChooseSheetState extends State<_ChooseSheet> {
  late Priced? _variant = widget.dish.variants.firstOrNull;
  final _chosen = <Priced>[];

  int _count(AddonGroup g) => g.addons.where(_chosen.contains).length;

  void _toggle(AddonGroup g, Priced a) => setState(() {
    if (_chosen.remove(a)) return;
    if (g.max == 1) _chosen.removeWhere(g.addons.contains);
    if (_count(g) < g.max) _chosen.add(a);
  });

  @override
  Widget build(BuildContext context) {
    final line = CartLine(widget.dish, variant: _variant, addons: [for (final g in widget.dish.groups) ...g.addons.where(_chosen.contains)]);
    final short = widget.dish.groups.where((g) => _count(g) < g.min).firstOrNull;
    final heading = Theme.of(context).textTheme.titleMedium;
    return SafeArea(
      child: ConstrainedBox(
        constraints: BoxConstraints(maxHeight: MediaQuery.sizeOf(context).height * 0.85),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Flexible(
              child: ListView(
                shrinkWrap: true,
                padding: const EdgeInsets.all(Tokens.spaceMd),
                children: [
                  Text(widget.dish.name, style: Theme.of(context).textTheme.titleLarge),
                  if (widget.dish.variants.isNotEmpty) ...[
                    Padding(
                      padding: const EdgeInsets.only(top: Tokens.spaceMd),
                      child: Text('Size', style: heading),
                    ),
                    RadioGroup<Priced>(
                      groupValue: _variant,
                      onChanged: (v) => setState(() => _variant = v),
                      child: Column(
                        children: [for (final v in widget.dish.variants) RadioListTile(value: v, title: Text(v.name), secondary: Text(formatMoney(v.price)), contentPadding: EdgeInsets.zero)],
                      ),
                    ),
                  ],
                  for (final g in widget.dish.groups) ...[
                    Padding(
                      padding: const EdgeInsets.only(top: Tokens.spaceMd),
                      child: Text('${g.name}, choose ${g.min == g.max ? g.min : '${g.min} to ${g.max}'}', style: heading),
                    ),
                    for (final a in g.addons)
                      CheckboxListTile(
                        value: _chosen.contains(a),
                        onChanged: a.available ? (_) => _toggle(g, a) : null,
                        title: Text(a.available ? a.name : '${a.name} (sold out)'),
                        secondary: a.price == 0 ? null : Text(formatMoney(a.price)),
                        contentPadding: EdgeInsets.zero,
                      ),
                  ],
                ],
              ),
            ),
            Padding(
              padding: const EdgeInsets.all(Tokens.spaceMd),
              child: SizedBox(
                width: double.infinity,
                child: FilledButton(onPressed: short == null ? () => Navigator.pop(context, line) : null, child: Text(short == null ? 'Add for ${formatMoney(line.unit)}' : 'Choose: ${short.name}')),
              ),
            ),
          ],
        ),
      ),
    );
  }
}

class CartScreen extends StatefulWidget {
  const CartScreen({super.key, required this.title, required this.cart, required this.job, required this.branchId, this.table, this.adding});

  final String title;
  final List<CartLine> cart;
  final Job job;
  final String branchId;
  final DiningTable? table;
  final Order? adding;

  @override
  State<CartScreen> createState() => _CartScreenState();
}

class _CartScreenState extends State<CartScreen> {
  Json? _quote;
  String? _problem;
  bool _sending = false;
  int _asked = 0;

  // One key until the server answers. If an answer gets lost, sending again returns the order already made.
  String _key = newKey();

  Json get _order => {
    'branchId': widget.branchId,
    'fulfilment': widget.table == null ? 'TAKEAWAY' : 'DINE_IN',
    'tableId': ?widget.table?.id,
    'lines': [for (final l in widget.cart) l.toJson()],
  };
  Set<Object?> get _soldOut => {...?(_quote?['unavailable'] as List<Object?>?)};

  @override
  void initState() {
    super.initState();
    unawaited(_price());
  }

  Future<void> _price() async {
    final mine = ++_asked;
    setState(() => _quote = null);
    try {
      final quote = await widget.job.api.post('/orders/quote', _order) as Json;
      if (mounted && mine == _asked) {
        setState(() {
          _quote = quote;
          _problem = null;
        });
      }
    } on ApiException catch (e) {
      if (mounted && mine == _asked) setState(() => _problem = e.message);
    }
  }

  void _change(CartLine line, int quantity) {
    quantity < 1 ? widget.cart.remove(line) : line.quantity = quantity.clamp(1, 99);
    if (widget.cart.isEmpty) return Navigator.pop(context, false);
    unawaited(_price());
  }

  Future<void> _note(CartLine line) async {
    final text = await showDialog<String>(context: context, builder: (_) => _NoteDialog(line));
    if (text != null && mounted) setState(() => line.note = text);
  }

  Future<void> _send() async {
    setState(() {
      _sending = true;
      _problem = null;
    });
    try {
      final order = widget.adding;
      if (order == null) {
        await widget.job.api.post('/orders', _order, _key);
      } else {
        await widget.job.api.post('/orders/${order.id}/lines', {'version': order.version, 'lines': _order['lines']});
      }
      if (mounted) Navigator.pop(context, true);
    } on ApiException catch (e) {
      if (!mounted) return;
      final refused = e.status >= 400 && e.status < 500;
      if (refused) _key = newKey(); // nothing was saved, so the next try is a new order
      setState(() {
        _sending = false;
        _problem = e.message;
      });
      if (refused) {
        await _price();
        if (mounted) setState(() => _problem = e.message);
      }
    }
  }

  @override
  Widget build(BuildContext context) {
    final quote = _quote;
    final soldOut = _soldOut;
    return Scaffold(
      appBar: AppBar(title: Text(widget.title)),
      body: ListView(
        padding: const EdgeInsets.all(Tokens.spaceMd),
        children: [
          for (final l in widget.cart)
            Padding(
              padding: const EdgeInsets.only(bottom: Tokens.spaceMd),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(l.dish.name, style: Theme.of(context).textTheme.titleMedium),
                  if (l.details.isNotEmpty) Text(l.details),
                  if (soldOut.contains(l.dish.id))
                    Text(
                      'Sold out. Remove it to continue.',
                      style: TextStyle(color: Theme.of(context).colorScheme.error, fontWeight: FontWeight.w600),
                    ),
                  Wrap(
                    crossAxisAlignment: WrapCrossAlignment.center,
                    children: [
                      IconButton.outlined(tooltip: 'One less ${l.dish.name}', onPressed: _sending ? null : () => _change(l, l.quantity - 1), icon: const Icon(Icons.remove)),
                      Padding(
                        padding: const EdgeInsets.symmetric(horizontal: Tokens.spaceMd),
                        child: Text('${l.quantity}', style: Theme.of(context).textTheme.titleMedium),
                      ),
                      IconButton.outlined(tooltip: 'One more ${l.dish.name}', onPressed: _sending ? null : () => _change(l, l.quantity + 1), icon: const Icon(Icons.add)),
                      TextButton(onPressed: _sending ? null : () => _note(l), child: Text(l.note.isEmpty ? 'Add note' : 'Change note')),
                    ],
                  ),
                ],
              ),
            ),
          const Divider(),
          if (quote != null) ...[_Sum('Items', quote['subtotal']! as int), if (quote['tax'] != 0) _Sum('GST', quote['tax']! as int), _Sum('Total', quote['total']! as int, bold: true)],
          if (_problem != null)
            Padding(
              padding: const EdgeInsets.only(top: Tokens.spaceMd),
              child: Semantics(
                liveRegion: true,
                child: Text(
                  _problem!,
                  style: TextStyle(color: Theme.of(context).colorScheme.error, fontWeight: FontWeight.w600),
                ),
              ),
            ),
          if (_problem != null && quote == null) TextButton(onPressed: _price, child: const Text('Try again')),
        ],
      ),
      bottomNavigationBar: SafeArea(
        minimum: const EdgeInsets.all(Tokens.spaceMd),
        child: FilledButton(
          onPressed: _sending || quote == null || soldOut.isNotEmpty ? null : _send,
          child: _sending ? const SizedBox.square(dimension: 22, child: CircularProgressIndicator(strokeWidth: 3, semanticsLabel: 'Sending')) : const Text('Send to the kitchen'),
        ),
      ),
    );
  }
}

class _Sum extends StatelessWidget {
  const _Sum(this.label, this.paise, {this.bold = false});
  final String label;
  final int paise;
  final bool bold;

  @override
  Widget build(BuildContext context) {
    final style = bold ? Theme.of(context).textTheme.titleLarge : Theme.of(context).textTheme.bodyLarge;
    return SizedBox(
      width: double.infinity,
      child: Wrap(
        alignment: WrapAlignment.spaceBetween,
        spacing: Tokens.spaceMd,
        children: [
          Text(label, style: style),
          Text(formatMoney(paise), style: style),
        ],
      ),
    );
  }
}

class _NoteDialog extends StatefulWidget {
  const _NoteDialog(this.line);
  final CartLine line;

  @override
  State<_NoteDialog> createState() => _NoteDialogState();
}

class _NoteDialogState extends State<_NoteDialog> {
  late final _text = TextEditingController(text: widget.line.note);

  @override
  void dispose() {
    _text.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => AlertDialog(
    title: Text('Note for ${widget.line.dish.name}'),
    content: TextField(
      controller: _text,
      autofocus: true,
      maxLength: 200,
      decoration: const InputDecoration(labelText: 'For the kitchen'),
    ),
    actions: [
      TextButton(onPressed: () => Navigator.pop(context), child: const Text('Cancel')),
      FilledButton(onPressed: () => Navigator.pop(context, _text.text.trim()), child: const Text('Save')),
    ],
  );
}
