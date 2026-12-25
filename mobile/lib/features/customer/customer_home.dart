import 'dart:async';

import 'package:material_ui/material_ui.dart';

import '../../core/session/session.dart';
import '../../core/theme/tokens.dart';
import 'account.dart';
import 'links.dart';
import 'scan_screen.dart';
import 'start_order.dart';

/// Opens the camera and gives what it read. Replaced in tests, which have no camera.
Future<Destination?> Function(BuildContext context) scanCode = (context) => Navigator.of(context).push<Destination>(MaterialPageRoute(builder: (_) => const ScanScreen()));

/// The customer app: order from a table code or a restaurant's link, follow orders, keep addresses.
class CustomerHome extends StatefulWidget {
  const CustomerHome({super.key, required this.session, this.links});
  final Session session;

  /// Links that opened the app, such as a table code scanned with the phone's own camera.
  final Stream<Uri>? links;

  @override
  State<CustomerHome> createState() => _CustomerHomeState();
}

class _CustomerHomeState extends State<CustomerHome> {
  int _tab = 0;
  StreamSubscription<Uri>? _listening;
  final _typed = TextEditingController();
  String? _problem;

  @override
  void initState() {
    super.initState();
    _listening = widget.links?.listen((uri) {
      final where = Destination.read(uri.toString());
      if (where != null && mounted) unawaited(_go(where));
    });
  }

  @override
  void dispose() {
    unawaited(_listening?.cancel());
    _typed.dispose();
    super.dispose();
  }

  Future<void> _go(Destination where) async {
    setState(() => _problem = null);
    final api = widget.session.api;
    await Navigator.of(context).push(
      MaterialPageRoute<void>(
        builder: (_) => switch (where) {
          TableCode(:final publicId) => TableCodeScreen(api: api, publicId: publicId),
          RestaurantLink(:final slug) => RestaurantScreen(api: api, slug: slug),
        },
      ),
    );
  }

  Future<void> _scan() async {
    final where = await scanCode(context);
    if (where != null && mounted) await _go(where);
  }

  void _open() {
    final where = Destination.read(_typed.text);
    if (where == null) return setState(() => _problem = 'Type the code under the QR code, or paste the restaurant’s link.');
    _typed.clear();
    unawaited(_go(where));
  }

  @override
  Widget build(BuildContext context) {
    final api = widget.session.api;
    final text = Theme.of(context).textTheme;
    return Scaffold(
      appBar: AppBar(title: Text(const ['Order', 'My orders', 'Account'][_tab])),
      body: switch (_tab) {
        0 => ListView(
          padding: const EdgeInsets.all(Tokens.spaceLg),
          children: [
            Text('At a restaurant? Scan the code on your table to see the menu and order.', style: text.bodyLarge),
            const SizedBox(height: Tokens.spaceMd),
            FilledButton.icon(onPressed: _scan, icon: const Icon(Icons.qr_code_scanner), label: const Text('Scan the table code')),
            const SizedBox(height: Tokens.spaceXl),
            Text('Or type the code, or paste a restaurant’s link', style: text.titleMedium),
            TextField(
              controller: _typed,
              decoration: InputDecoration(labelText: 'Code or link', errorText: _problem),
              textInputAction: TextInputAction.go,
              onSubmitted: (_) => _open(),
            ),
            const SizedBox(height: Tokens.spaceSm),
            OutlinedButton(onPressed: _open, child: const Text('Open')),
          ],
        ),
        1 => HistoryTab(api: api),
        _ => ListView(
          children: [
            ListTile(
              leading: const Icon(Icons.home_outlined),
              title: const Text('Saved addresses'),
              onTap: () => Navigator.of(context).push(MaterialPageRoute<void>(builder: (_) => AddressesScreen(api: api))),
            ),
            ListTile(leading: const Icon(Icons.logout), title: const Text('Sign out'), onTap: widget.session.signOut),
          ],
        ),
      },
      bottomNavigationBar: NavigationBar(
        selectedIndex: _tab,
        onDestinationSelected: (i) => setState(() => _tab = i),
        destinations: const [
          NavigationDestination(icon: Icon(Icons.restaurant_menu), label: 'Order'),
          NavigationDestination(icon: Icon(Icons.receipt_long), label: 'My orders'),
          NavigationDestination(icon: Icon(Icons.person_outline), label: 'Account'),
        ],
      ),
    );
  }
}
