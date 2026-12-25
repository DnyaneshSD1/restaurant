import 'dart:async';

import 'package:material_ui/material_ui.dart';

import '../../core/api/api_client.dart';
import '../../core/theme/tokens.dart';
import '../work/models.dart' show MenuCategory;
import 'menu_cart.dart';
import 'models.dart';

/// After scanning a table: who the restaurant is, which branch if the code is for all of them, then the menu.
class TableCodeScreen extends StatefulWidget {
  const TableCodeScreen({super.key, required this.api, required this.publicId});
  final ApiClient api;
  final String publicId;

  @override
  State<TableCodeScreen> createState() => _TableCodeScreenState();
}

class _TableCodeScreenState extends State<TableCodeScreen> {
  Json? _greeting;
  String? _problem;
  bool _joining = false;

  @override
  void initState() {
    super.initState();
    unawaited(_load());
  }

  Future<void> _load() async {
    setState(() => _problem = null);
    try {
      final g = await widget.api.get('/qr/${Uri.encodeComponent(widget.publicId)}') as Json;
      if (!mounted) return;
      setState(() => _greeting = g);
      final branches = (g['branches']! as List<Object?>).cast<Json>();
      if (branches.length == 1) await _join(branches.single['id']! as String);
    } on ApiException catch (e) {
      if (mounted) setState(() => _problem = e.message);
    }
  }

  Future<void> _join(String branchId) async {
    setState(() {
      _joining = true;
      _problem = null;
    });
    try {
      final visit = await widget.api.post('/qr/${Uri.encodeComponent(widget.publicId)}/sessions', {'branchId': branchId}) as Json;
      if (!mounted) return;
      final session = visit['sessionId'] as String?;
      await Navigator.of(context).pushReplacement(
        MaterialPageRoute<void>(
          builder: (_) => CustomerMenuScreen(
            api: widget.api,
            title: _greeting!['restaurantName']! as String,
            menu: MenuCategory.all(visit['menu']),
            where: Where(branchId: visit['branchId']! as String, fulfilment: session == null ? 'TAKEAWAY' : 'DINE_IN', tableSessionId: session, tableLabel: visit['tableLabel'] as String?),
          ),
        ),
      );
    } on ApiException catch (e) {
      if (mounted) {
        setState(() {
          _problem = e.message;
          _joining = false;
        });
      }
    }
  }

  @override
  Widget build(BuildContext context) {
    final g = _greeting;
    final branches = (g?['branches'] as List<Object?>? ?? const []).cast<Json>();
    return Scaffold(
      appBar: AppBar(title: Text(g?['restaurantName'] as String? ?? 'Opening the menu')),
      body: Padding(
        padding: const EdgeInsets.all(Tokens.spaceLg),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          spacing: Tokens.spaceMd,
          children: [
            if (_problem != null) ...[
              Semantics(liveRegion: true, child: Text(_problem!)),
              FilledButton(onPressed: g == null ? _load : null, child: const Text('Try again')),
            ] else if (g == null || _joining)
              const Center(child: CircularProgressIndicator(semanticsLabel: 'Opening the menu'))
            else if (branches.isEmpty)
              const Text('We are closed right now. Please ask the staff for help.')
            else ...[
              Text('Which branch are you at?', style: Theme.of(context).textTheme.titleMedium),
              for (final b in branches) OutlinedButton(onPressed: () => _join(b['id']! as String), child: Text(b['name']! as String)),
            ],
          ],
        ),
      ),
    );
  }
}

/// A restaurant's own link: choose a branch and pick-up or delivery, then the menu.
class RestaurantScreen extends StatefulWidget {
  const RestaurantScreen({super.key, required this.api, required this.slug});
  final ApiClient api;
  final String slug;

  @override
  State<RestaurantScreen> createState() => _RestaurantScreenState();
}

class _RestaurantScreenState extends State<RestaurantScreen> {
  Storefront? _page;
  String? _problem;
  String? _branchId;
  String _fulfilment = 'TAKEAWAY';
  bool _opening = false;

  @override
  void initState() {
    super.initState();
    unawaited(_load());
  }

  Future<void> _load() async {
    setState(() => _problem = null);
    try {
      final page = Storefront.from(await widget.api.get('/public/restaurants/${Uri.encodeComponent(widget.slug)}') as Json);
      if (mounted)
        setState(() {
          _page = page;
          _branchId = page.branches.where((b) => b.open).firstOrNull?.id;
        });
    } on ApiException catch (e) {
      if (mounted) setState(() => _problem = e.message);
    }
  }

  Future<void> _open() async {
    final page = _page!;
    setState(() {
      _opening = true;
      _problem = null;
    });
    try {
      final menu = await widget.api.get('/public/restaurants/${Uri.encodeComponent(page.slug)}/menu?branchId=$_branchId');
      if (!mounted) return;
      await Navigator.of(context).push(
        MaterialPageRoute<void>(
          builder: (_) => CustomerMenuScreen(
            api: widget.api,
            title: page.name,
            menu: MenuCategory.all(menu),
            where: Where(branchId: _branchId!, fulfilment: _fulfilment, payOnline: page.payOnline),
          ),
        ),
      );
    } on ApiException catch (e) {
      if (mounted) setState(() => _problem = e.message);
    } finally {
      if (mounted) setState(() => _opening = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final page = _page;
    final text = Theme.of(context).textTheme;
    final open = page?.branches.where((b) => b.open).toList() ?? const <PublicBranch>[];
    final branch = open.where((b) => b.id == _branchId).firstOrNull;
    return Scaffold(
      appBar: AppBar(title: Text(page?.name ?? 'Restaurant')),
      body: page == null
          ? Center(
              child: _problem == null
                  ? const CircularProgressIndicator(semanticsLabel: 'Loading')
                  : Padding(
                      padding: const EdgeInsets.all(Tokens.spaceLg),
                      child: Column(
                        mainAxisSize: MainAxisSize.min,
                        spacing: Tokens.spaceMd,
                        children: [
                          Text(_problem!, textAlign: TextAlign.center),
                          FilledButton(onPressed: _load, child: const Text('Try again')),
                        ],
                      ),
                    ),
            )
          : ListView(
              padding: const EdgeInsets.all(Tokens.spaceLg),
              children: [
                Semantics(header: true, child: Text(page.name, style: text.headlineSmall)),
                if (page.cuisines.isNotEmpty) Text(page.cuisines.join(' · ')),
                if (page.rating != null && page.ratingCount > 0) Text('${page.rating!.toStringAsFixed(1)} out of 5 from ${page.ratingCount} ${page.ratingCount == 1 ? 'review' : 'reviews'}'),
                const SizedBox(height: Tokens.spaceLg),
                if (open.isEmpty)
                  Text('${page.name} is not taking orders right now. Please try again later.')
                else ...[
                  if (open.length > 1) ...[
                    Text('Branch', style: text.titleMedium),
                    for (final b in open)
                      ListTile(
                        title: Text(b.name),
                        subtitle: Text('${b.line1}, ${b.city}'),
                        selected: b.id == _branchId,
                        trailing: b.id == _branchId ? const Icon(Icons.check, semanticLabel: 'Chosen') : null,
                        onTap: () => setState(() {
                          _branchId = b.id;
                          if (!b.delivery) _fulfilment = 'TAKEAWAY';
                        }),
                      ),
                  ] else
                    Text('${open.single.name}, ${open.single.line1}, ${open.single.city}'),
                  const SizedBox(height: Tokens.spaceMd),
                  SegmentedButton<String>(
                    segments: [
                      const ButtonSegment(value: 'TAKEAWAY', label: Text('Pick up')),
                      ButtonSegment(value: 'DELIVERY', label: const Text('Delivery'), enabled: branch?.delivery ?? false),
                    ],
                    selected: {_fulfilment},
                    onSelectionChanged: (s) => setState(() => _fulfilment = s.single),
                  ),
                  if (!(branch?.delivery ?? false)) const Text('This branch does not deliver.'),
                  if (_problem != null)
                    Padding(
                      padding: const EdgeInsets.only(top: Tokens.spaceSm),
                      child: Text(_problem!, style: TextStyle(color: Theme.of(context).colorScheme.error)),
                    ),
                  const SizedBox(height: Tokens.spaceLg),
                  FilledButton(onPressed: _opening || _branchId == null ? null : _open, child: const Text('See the menu')),
                ],
              ],
            ),
    );
  }
}
