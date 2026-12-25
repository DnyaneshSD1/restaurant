import 'dart:async';

import 'package:material_ui/material_ui.dart';

import '../../core/api/api_client.dart';
import '../../core/money.dart';
import '../../core/theme/tokens.dart';
import '../work/models.dart' show statusWords;
import 'models.dart';
import 'tracking_screen.dart';

const states = {
  '35': 'Andaman and Nicobar Islands',
  '37': 'Andhra Pradesh',
  '12': 'Arunachal Pradesh',
  '18': 'Assam',
  '10': 'Bihar',
  '04': 'Chandigarh',
  '22': 'Chhattisgarh',
  '26': 'Dadra and Nagar Haveli and Daman and Diu',
  '07': 'Delhi',
  '30': 'Goa',
  '24': 'Gujarat',
  '06': 'Haryana',
  '02': 'Himachal Pradesh',
  '01': 'Jammu and Kashmir',
  '20': 'Jharkhand',
  '29': 'Karnataka',
  '32': 'Kerala',
  '38': 'Ladakh',
  '31': 'Lakshadweep',
  '23': 'Madhya Pradesh',
  '27': 'Maharashtra',
  '14': 'Manipur',
  '17': 'Meghalaya',
  '15': 'Mizoram',
  '13': 'Nagaland',
  '21': 'Odisha',
  '34': 'Puducherry',
  '03': 'Punjab',
  '08': 'Rajasthan',
  '11': 'Sikkim',
  '33': 'Tamil Nadu',
  '36': 'Telangana',
  '16': 'Tripura',
  '09': 'Uttar Pradesh',
  '05': 'Uttarakhand',
  '19': 'West Bengal',
};
const _how = {'DINE_IN': 'At the table', 'TAKEAWAY': 'Pick up', 'DELIVERY': 'Delivery'};

String _day(DateTime t) {
  final l = t.toLocal();
  const months = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
  return '${l.day} ${months[l.month - 1]} ${l.year}';
}

/// Every order this person has placed, at every restaurant, newest first.
class HistoryTab extends StatefulWidget {
  const HistoryTab({super.key, required this.api});
  final ApiClient api;

  @override
  State<HistoryTab> createState() => _HistoryTabState();
}

class _HistoryTabState extends State<HistoryTab> {
  final _rows = <PastOrder>[];
  String? _next;
  bool _loading = true;
  String? _problem;

  @override
  void initState() {
    super.initState();
    unawaited(_load(fresh: true));
  }

  Future<void> _load({bool fresh = false}) async {
    setState(() {
      _loading = true;
      _problem = null;
    });
    try {
      final page = await widget.api.page('/me/orders${!fresh && _next != null ? '?cursor=${Uri.encodeQueryComponent(_next!)}' : ''}');
      if (!mounted) return;
      setState(() {
        if (fresh) _rows.clear();
        _rows.addAll(page.rows.map(PastOrder.from));
        _next = page.next;
      });
    } on ApiException catch (e) {
      if (mounted) setState(() => _problem = e.message);
    } finally {
      if (mounted) setState(() => _loading = false);
    }
  }

  @override
  Widget build(BuildContext context) => RefreshIndicator(
    onRefresh: () => _load(fresh: true),
    child: ListView(
      padding: const EdgeInsets.symmetric(vertical: Tokens.spaceMd),
      children: [
        if (_rows.isEmpty && !_loading && _problem == null)
          const Padding(padding: EdgeInsets.all(Tokens.spaceLg), child: Text('You have not ordered yet. Scan the code at a restaurant, or open its link, to start.')),
        for (final o in _rows)
          ListTile(
            title: Text(o.restaurant),
            subtitle: Text(
              '${o.branch} · ${_how[o.fulfilment]} · ${o.items} ${o.items == 1 ? 'item' : 'items'} · ${_day(o.createdAt)}'
              '\n${statusWords[o.status] ?? o.status}${(o.status == 'COMPLETED' || o.status == 'DELIVERED') && !o.reviewed ? ' · Add a review' : ''}',
            ),
            isThreeLine: true,
            trailing: Text(formatMoney(o.total)),
            onTap: () async {
              await Navigator.of(context).push(
                MaterialPageRoute<void>(
                  builder: (_) => TrackingScreen(api: widget.api, orderId: o.id),
                ),
              );
              if (mounted) unawaited(_load(fresh: true));
            },
          ),
        if (_problem != null) ...[
          Padding(padding: const EdgeInsets.all(Tokens.spaceMd), child: Text(_problem!)),
          Center(
            child: FilledButton(
              onPressed: () => _load(fresh: _rows.isEmpty),
              child: const Text('Try again'),
            ),
          ),
        ],
        if (_loading)
          const Padding(
            padding: EdgeInsets.all(Tokens.spaceMd),
            child: Center(child: CircularProgressIndicator(semanticsLabel: 'Loading')),
          ),
        if (_next != null && !_loading)
          Center(
            child: OutlinedButton(onPressed: _load, child: const Text('Show more')),
          ),
      ],
    ),
  );
}

/// Addresses this person keeps for delivery. They belong to the person, not to any restaurant.
class AddressesScreen extends StatefulWidget {
  const AddressesScreen({super.key, required this.api});
  final ApiClient api;

  @override
  State<AddressesScreen> createState() => _AddressesScreenState();
}

class _AddressesScreenState extends State<AddressesScreen> {
  List<SavedAddress>? _rows;
  String? _problem;
  final _label = TextEditingController(), _line1 = TextEditingController(), _line2 = TextEditingController(), _city = TextEditingController(), _pin = TextEditingController();
  String? _state;
  Map<String, String> _errors = const {};
  bool _busy = false;

  @override
  void initState() {
    super.initState();
    unawaited(_load());
  }

  @override
  void dispose() {
    for (final c in [_label, _line1, _line2, _city, _pin]) {
      c.dispose();
    }
    super.dispose();
  }

  Future<void> _load() async {
    try {
      final rows = (await widget.api.get('/me/addresses') as List<Object?>).cast<Json>().map(SavedAddress.from).toList();
      if (mounted) setState(() => _rows = rows);
    } on ApiException catch (e) {
      if (mounted) setState(() => _problem = e.message);
    }
  }

  Future<void> _act(Future<void> Function() action) async {
    setState(() {
      _busy = true;
      _problem = null;
    });
    try {
      await action();
      await _load();
    } on ApiException catch (e) {
      if (mounted) setState(() => _problem = e.fields.values.firstOrNull ?? e.message);
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  void _add() {
    final errors = {
      if (_line1.text.trim().length < 3) 'line1': 'Enter the house and street',
      if (_city.text.trim().length < 2) 'city': 'Enter the city',
      if (_state == null) 'state': 'Choose the state',
      if (!RegExp(r'^[1-9]\d{5}$').hasMatch(_pin.text.trim())) 'pin': 'Enter a 6-digit PIN code',
    };
    setState(() => _errors = errors);
    if (errors.isNotEmpty) return;
    unawaited(
      _act(() async {
        await widget.api.post('/me/addresses', {
          if (_label.text.trim().isNotEmpty) 'label': _label.text.trim(),
          'address': {'line1': _line1.text.trim(), if (_line2.text.trim().isNotEmpty) 'line2': _line2.text.trim(), 'city': _city.text.trim(), 'stateCode': _state, 'pinCode': _pin.text.trim()},
        });
        for (final c in [_label, _line1, _line2, _city, _pin]) {
          c.clear();
        }
        setState(() => _state = null);
      }),
    );
  }

  @override
  Widget build(BuildContext context) {
    final rows = _rows;
    return Scaffold(
      appBar: AppBar(title: const Text('Saved addresses')),
      body: ListView(
        padding: const EdgeInsets.all(Tokens.spaceMd),
        children: [
          if (rows == null && _problem == null) const Center(child: CircularProgressIndicator(semanticsLabel: 'Loading')),
          if (rows != null && rows.isEmpty) const Text('No saved addresses yet.'),
          for (final a in rows ?? const <SavedAddress>[])
            ListTile(
              contentPadding: EdgeInsets.zero,
              title: Text(a.label ?? 'Address'),
              subtitle: Text(a.oneLine),
              trailing: IconButton(
                tooltip: 'Delete ${a.label ?? a.line1}',
                onPressed: _busy ? null : () => _act(() => widget.api.delete('/me/addresses/${a.id}')),
                icon: Icon(Icons.delete_outline, semanticLabel: 'Delete ${a.label ?? a.line1}'),
              ),
            ),
          if (_problem != null) Text(_problem!, style: TextStyle(color: Theme.of(context).colorScheme.error)),
          const Divider(height: Tokens.spaceXl),
          Semantics(header: true, child: Text('Add an address', style: Theme.of(context).textTheme.titleMedium)),
          TextField(
            controller: _label,
            maxLength: 40,
            decoration: const InputDecoration(labelText: 'Call it (optional)', hintText: 'Home, Office'),
          ),
          TextField(
            controller: _line1,
            decoration: InputDecoration(labelText: 'House and street', errorText: _errors['line1']),
          ),
          TextField(
            controller: _line2,
            decoration: const InputDecoration(labelText: 'Area (optional)'),
          ),
          TextField(
            controller: _city,
            decoration: InputDecoration(labelText: 'City', errorText: _errors['city']),
          ),
          DropdownButtonFormField<String>(
            initialValue: _state,
            isExpanded: true,
            decoration: InputDecoration(labelText: 'State', errorText: _errors['state']),
            items: [
              for (final e in states.entries.toList()..sort((a, b) => a.value.compareTo(b.value)))
                DropdownMenuItem(
                  value: e.key,
                  child: Text(e.value, overflow: TextOverflow.ellipsis),
                ),
            ],
            onChanged: (v) => setState(() => _state = v),
          ),
          TextField(
            controller: _pin,
            keyboardType: TextInputType.number,
            decoration: InputDecoration(labelText: 'PIN code', errorText: _errors['pin']),
          ),
          const SizedBox(height: Tokens.spaceMd),
          FilledButton(onPressed: _busy ? null : _add, child: const Text('Save address')),
        ],
      ),
    );
  }
}
