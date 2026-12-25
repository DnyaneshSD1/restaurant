import 'dart:async';

import 'package:material_ui/material_ui.dart';

import '../../core/api/api_client.dart';
import '../../core/money.dart';
import '../../core/phone.dart';
import '../../core/theme/tokens.dart';
import '../work/models.dart';
import '../work/take_order_screen.dart' show ChooseSheet;
import 'models.dart';
import 'tracking_screen.dart';

/// Where an order goes: the branch, how it is served, and the table visit for a table code.
class Where {
  const Where({required this.branchId, required this.fulfilment, this.tableSessionId, this.tableLabel, this.payOnline = false});
  final String branchId, fulfilment;
  final String? tableSessionId, tableLabel;
  final bool payOnline;
  bool get delivery => fulfilment == 'DELIVERY';
  Json toJson() => {'branchId': branchId, 'fulfilment': fulfilment, 'tableSessionId': ?tableSessionId};
}

/// The menu for a customer: tap a dish to add it, then review the order.
class CustomerMenuScreen extends StatefulWidget {
  const CustomerMenuScreen({super.key, required this.api, required this.title, required this.menu, required this.where});
  final ApiClient api;
  final String title;
  final List<MenuCategory> menu;
  final Where where;

  @override
  State<CustomerMenuScreen> createState() => _CustomerMenuScreenState();
}

class _CustomerMenuScreenState extends State<CustomerMenuScreen> {
  final _cart = <CartLine>[];

  Future<void> _tap(Dish dish) async {
    final line = dish.needsChoice ? await showModalBottomSheet<CartLine>(context: context, isScrollControlled: true, builder: (_) => ChooseSheet(dish)) : CartLine(dish);
    if (line == null || !mounted) return;
    setState(() {
      final same = _cart.where((l) => l.sameAs(line)).firstOrNull;
      same == null ? _cart.add(line) : same.quantity++;
    });
  }

  @override
  Widget build(BuildContext context) {
    final count = _cart.fold(0, (n, l) => n + l.quantity);
    final text = Theme.of(context).textTheme;
    return Scaffold(
      appBar: AppBar(title: Text(widget.title)),
      body: widget.menu.isEmpty
          ? const Center(child: Text('The menu is empty right now.'))
          : ListView(
              padding: const EdgeInsets.only(bottom: 96),
              children: [
                if (widget.where.tableLabel != null)
                  Padding(
                    padding: const EdgeInsets.all(Tokens.spaceMd),
                    child: Text('You are at table ${widget.where.tableLabel}', style: text.titleMedium),
                  ),
                for (final c in widget.menu) ...[
                  Padding(
                    padding: const EdgeInsets.fromLTRB(Tokens.spaceMd, Tokens.spaceLg, Tokens.spaceMd, Tokens.spaceSm),
                    child: Semantics(header: true, child: Text(c.name, style: text.titleLarge)),
                  ),
                  for (final d in c.items)
                    ListTile(
                      enabled: d.available,
                      title: Text(d.name),
                      subtitle: Text('${d.diet}, ${d.variants.isEmpty ? '' : 'from '}${formatMoney(d.price)}${d.available ? '' : ', sold out'}'),
                      trailing: switch (_cart.where((l) => l.dish.id == d.id).fold(0, (n, l) => n + l.quantity)) {
                        0 => Icon(Icons.add, semanticLabel: 'Add ${d.name}'),
                        final n => Text('$n', style: text.titleLarge, semanticsLabel: '$n in your order'),
                      },
                      onTap: () => _tap(d),
                    ),
                ],
              ],
            ),
      bottomNavigationBar: count == 0
          ? null
          : SafeArea(
              child: Padding(
                padding: const EdgeInsets.all(Tokens.spaceMd),
                child: FilledButton(
                  onPressed: () async {
                    await Navigator.of(context).push(
                      MaterialPageRoute<void>(
                        builder: (_) => CustomerCartScreen(api: widget.api, cart: _cart, where: widget.where),
                      ),
                    );
                    if (mounted) setState(() {});
                  },
                  child: Text('Review $count ${count == 1 ? 'item' : 'items'}'),
                ),
              ),
            ),
    );
  }
}

/// The order with the server's own total, the delivery address if needed, then Place order.
class CustomerCartScreen extends StatefulWidget {
  const CustomerCartScreen({super.key, required this.api, required this.cart, required this.where});
  final ApiClient api;
  final List<CartLine> cart;
  final Where where;

  @override
  State<CustomerCartScreen> createState() => _CustomerCartScreenState();
}

class _CustomerCartScreenState extends State<CustomerCartScreen> {
  Json? _quote;
  String? _problem;
  bool _sending = false;
  int _asked = 0;
  Json? _address;
  String _key = newKey();

  Json get _order => {
    ...widget.where.toJson(),
    'deliveryAddress': ?_address,
    'lines': [for (final l in widget.cart) l.toJson()],
  };

  @override
  void initState() {
    super.initState();
    if (!widget.where.delivery) unawaited(_price());
  }

  Future<void> _price() async {
    final mine = ++_asked;
    setState(() => _quote = null);
    try {
      final quote = await widget.api.post('/orders/quote', _order) as Json;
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
    if (widget.cart.isEmpty) return Navigator.pop(context);
    if (!widget.where.delivery || _address != null) unawaited(_price());
    setState(() {});
  }

  Future<void> _send() async {
    setState(() {
      _sending = true;
      _problem = null;
    });
    try {
      final order = await widget.api.post('/orders', _order, _key) as Json;
      widget.cart.clear();
      if (!mounted) return;
      await Navigator.of(context).pushAndRemoveUntil(
        MaterialPageRoute<void>(
          builder: (_) => TrackingScreen(api: widget.api, orderId: order['id']! as String),
        ),
        (r) => r.isFirst,
      );
    } on ApiException catch (e) {
      if (!mounted) return;
      if (e.status >= 400 && e.status < 500) _key = newKey(); // nothing was saved, so the next try is a new order
      setState(() {
        _sending = false;
        _problem = e.message;
      });
    }
  }

  @override
  Widget build(BuildContext context) {
    final quote = _quote;
    final soldOut = {...?(quote?['unavailable'] as List<Object?>?)};
    final needsAddress = widget.where.delivery && _address == null;
    return Scaffold(
      appBar: AppBar(title: const Text('Your order')),
      body: ListView(
        padding: const EdgeInsets.all(Tokens.spaceMd),
        children: [
          for (final l in widget.cart)
            ListTile(
              contentPadding: EdgeInsets.zero,
              title: Text('${l.dish.name}${soldOut.contains(l.dish.id) ? ' (sold out)' : ''}'),
              subtitle: l.details.isEmpty ? null : Text(l.details),
              trailing: Row(
                mainAxisSize: MainAxisSize.min,
                children: [
                  IconButton(
                    onPressed: () => _change(l, l.quantity - 1),
                    icon: Icon(Icons.remove, semanticLabel: 'One less ${l.dish.name}'),
                  ),
                  Text('${l.quantity}'),
                  IconButton(
                    onPressed: () => _change(l, l.quantity + 1),
                    icon: Icon(Icons.add, semanticLabel: 'One more ${l.dish.name}'),
                  ),
                ],
              ),
            ),
          const Divider(),
          if (widget.where.delivery)
            _address == null
                ? AddressForm(
                    api: widget.api,
                    onDone: (a) {
                      setState(() => _address = a);
                      unawaited(_price());
                    },
                  )
                : ListTile(
                    contentPadding: EdgeInsets.zero,
                    title: Text('Deliver to ${_address!['name']}, ${_address!['phone']}'),
                    subtitle: Text([_address!['line1'], ?_address!['line2'], _address!['city'], _address!['pinCode']].join(', ')),
                    trailing: TextButton(onPressed: () => setState(() => _address = null), child: const Text('Change')),
                  ),
          if (quote != null) ...[
            _Sum('Items', quote['subtotal']! as int),
            if (quote['tax'] != 0) _Sum('GST', quote['tax']! as int),
            if (quote['delivery'] != 0) _Sum('Delivery', quote['delivery']! as int),
            _Sum('Total', quote['total']! as int, bold: true),
          ] else if (!needsAddress && _problem == null)
            const Padding(
              padding: EdgeInsets.all(Tokens.spaceMd),
              child: Center(child: CircularProgressIndicator(semanticsLabel: 'Working out the total')),
            ),
          if (_problem != null)
            Semantics(
              liveRegion: true,
              child: Padding(
                padding: const EdgeInsets.symmetric(vertical: Tokens.spaceSm),
                child: Text(_problem!, style: TextStyle(color: Theme.of(context).colorScheme.error)),
              ),
            ),
          if (_problem != null && quote == null && !needsAddress) TextButton(onPressed: _price, child: const Text('Try again')),
          const SizedBox(height: Tokens.spaceSm),
          Text(switch ((widget.where.tableSessionId != null, widget.where.payOnline)) {
            (true, _) => 'Pay at the restaurant.',
            (false, true) => 'You can pay online once the restaurant has your order, or pay when you ${widget.where.delivery ? 'receive' : 'collect'} it.',
            (false, false) => 'Pay the restaurant when you ${widget.where.delivery ? 'receive' : 'collect'} it.',
          }),
        ],
      ),
      bottomNavigationBar: SafeArea(
        child: Padding(
          padding: const EdgeInsets.all(Tokens.spaceMd),
          child: FilledButton(
            onPressed: _sending || quote == null || soldOut.isNotEmpty || needsAddress ? null : _send,
            child: _sending ? const SizedBox.square(dimension: 22, child: CircularProgressIndicator(strokeWidth: 3, semanticsLabel: 'Sending')) : const Text('Place order'),
          ),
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
    final style = bold ? Theme.of(context).textTheme.titleMedium?.copyWith(fontWeight: FontWeight.w700) : null;
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: Tokens.spaceXs),
      child: Row(
        children: [
          Expanded(child: Text(label, style: style)),
          Text(formatMoney(paise), style: style),
        ],
      ),
    );
  }
}

/// A saved address or a new one, and the name and number for the door. Gives the order's deliveryAddress.
class AddressForm extends StatefulWidget {
  const AddressForm({super.key, required this.api, required this.onDone});
  final ApiClient api;
  final void Function(Json address) onDone;

  @override
  State<AddressForm> createState() => _AddressFormState();
}

class _AddressFormState extends State<AddressForm> {
  final _name = TextEditingController(), _phone = TextEditingController(), _line1 = TextEditingController(), _line2 = TextEditingController();
  final _city = TextEditingController(), _pin = TextEditingController();
  List<SavedAddress> _saved = const [];
  Map<String, String> _errors = const {};

  @override
  void initState() {
    super.initState();
    unawaited(() async {
      try {
        final rows = await widget.api.get('/me/addresses') as List<Object?>;
        if (mounted) setState(() => _saved = rows.cast<Json>().map(SavedAddress.from).toList());
      } on ApiException {
        // Typing the address still works.
      }
    }());
  }

  @override
  void dispose() {
    for (final c in [_name, _phone, _line1, _line2, _city, _pin]) {
      c.dispose();
    }
    super.dispose();
  }

  void _use(SavedAddress a) => setState(() {
    _line1.text = a.line1;
    _line2.text = a.line2 ?? '';
    _city.text = a.city;
    _pin.text = a.pinCode;
  });

  void _done() {
    final phone = indianMobile(_phone.text);
    final errors = {
      if (_name.text.trim().length < 2) 'name': 'Enter the name for the door',
      if (phone == null) 'phone': 'Enter a 10-digit Indian mobile number',
      if (_line1.text.trim().length < 3) 'line1': 'Enter the house and street',
      if (_city.text.trim().length < 2) 'city': 'Enter the city',
      if (!RegExp(r'^[1-9]\d{5}$').hasMatch(_pin.text.trim())) 'pin': 'Enter a 6-digit PIN code',
    };
    setState(() => _errors = errors);
    if (errors.isNotEmpty) return;
    widget.onDone({
      'name': _name.text.trim(),
      'phone': phone,
      'line1': _line1.text.trim(),
      if (_line2.text.trim().isNotEmpty) 'line2': _line2.text.trim(),
      'city': _city.text.trim(),
      'pinCode': _pin.text.trim(),
    });
  }

  Widget _field(String label, TextEditingController c, String key, {TextInputType? type, List<String>? hints}) => Padding(
    padding: const EdgeInsets.only(bottom: Tokens.spaceSm),
    child: TextField(
      controller: c,
      keyboardType: type,
      autofillHints: hints,
      decoration: InputDecoration(labelText: label, errorText: _errors[key]),
    ),
  );

  @override
  Widget build(BuildContext context) => Column(
    crossAxisAlignment: CrossAxisAlignment.stretch,
    children: [
      Semantics(header: true, child: Text('Where should we deliver?', style: Theme.of(context).textTheme.titleMedium)),
      if (_saved.isNotEmpty)
        Wrap(
          spacing: Tokens.spaceSm,
          children: [for (final a in _saved) ActionChip(label: Text(a.label ?? a.line1), tooltip: a.oneLine, onPressed: () => _use(a))],
        ),
      _field('Name for the door', _name, 'name', hints: const [AutofillHints.name]),
      _field('Mobile number', _phone, 'phone', type: TextInputType.phone, hints: const [AutofillHints.telephoneNumberNational]),
      _field('House and street', _line1, 'line1', hints: const [AutofillHints.streetAddressLine1]),
      _field('Area (optional)', _line2, 'line2', hints: const [AutofillHints.streetAddressLine2]),
      _field('City', _city, 'city', hints: const [AutofillHints.addressCity]),
      _field('PIN code', _pin, 'pin', type: TextInputType.number, hints: const [AutofillHints.postalCode]),
      OutlinedButton(onPressed: _done, child: const Text('Deliver here')),
    ],
  );
}
