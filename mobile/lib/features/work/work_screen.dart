import 'package:material_ui/material_ui.dart';

import '../../core/api/api_client.dart';
import '../../core/session/session.dart';
import '../../core/theme/tokens.dart';
import 'live.dart';
import 'models.dart';
import 'order_list.dart';
import 'take_order_screen.dart';

/// What this person may do here, and where. The server checks every action again.
class Job {
  Job(this.api, Json me, this.branches) : _permissions = (me['permissions']! as List<Object?>).cast<String>().toSet();

  final ApiClient api;
  final List<Branch> branches;
  final Set<String> _permissions;

  bool can(String permission) => _permissions.contains(permission);

  static Future<Job> load(ApiClient api) async {
    final [me, branches] = await Future.wait([api.get('/me'), api.get('/branches')]);
    return Job(api, me! as Json, (branches! as List<Object?>).cast<Json>().map(Branch.from).where((b) => b.open).toList());
  }
}

class WorkScreen extends StatelessWidget {
  const WorkScreen({super.key, required this.session, required this.place});

  final Session session;
  final Experience place;

  @override
  Widget build(BuildContext context) => Material(
        child: Live<Job>(
        load: () => Job.load(session.api),
        builder: (context, job, reload) => job.branches.isEmpty
            ? Scaffold(
                appBar: _bar(place, session),
                body: Center(
                  child: Padding(
                    padding: const EdgeInsets.all(Tokens.spaceLg),
                    child: Column(mainAxisSize: MainAxisSize.min, spacing: Tokens.spaceMd, children: [const Text('None of your branches is open.'), FilledButton(onPressed: reload, child: const Text('Check again'))]),
                  ),
                ),
              )
            : _Work(session: session, place: place, job: job),
        ),
      );
}

AppBar _bar(Experience place, Session session, [PreferredSizeWidget? bottom]) =>
    AppBar(title: Text(place.restaurantName ?? ''), bottom: bottom, actions: [TextButton(onPressed: session.signOut, child: const Text('Sign out'))]);

class _Work extends StatefulWidget {
  const _Work({required this.session, required this.place, required this.job});

  final Session session;
  final Experience place;
  final Job job;

  @override
  State<_Work> createState() => _WorkState();
}

class _WorkState extends State<_Work> {
  late Branch _branch = widget.job.branches.first;
  int _tab = 0;

  Job get _job => widget.job;

  Future<void> _takeOrder(DiningTable? table) => Navigator.of(context).push<void>(MaterialPageRoute(builder: (_) => TakeOrderScreen(job: _job, branchId: _branch.id, table: table)));

  @override
  Widget build(BuildContext context) {
    final tabs = [
      if (_job.can('table.view')) (icon: Icons.table_restaurant_outlined, label: 'Tables', body: _tables()),
      if (_job.can('order.view')) (icon: Icons.receipt_long_outlined, label: 'Orders', body: OrderList(key: ValueKey(_branch.id), job: _job, branchId: _branch.id)),
    ];
    return Scaffold(
      appBar: _bar(
        widget.place,
        widget.session,
        _job.branches.length < 2
            ? null
            : PreferredSize(
                preferredSize: const Size.fromHeight(64),
                child: Padding(
                  padding: const EdgeInsets.symmetric(horizontal: Tokens.spaceMd, vertical: Tokens.spaceSm),
                  child: DropdownButton<Branch>(
                    isExpanded: true,
                    value: _branch,
                    items: [for (final b in _job.branches) DropdownMenuItem(value: b, child: Text(b.name))],
                    onChanged: (b) => setState(() => _branch = b ?? _branch),
                  ),
                ),
              ),
      ),
      body: tabs.isEmpty ? const Center(child: Text('You have no work screens yet. Ask your manager.')) : tabs[_tab].body,
      bottomNavigationBar: tabs.length < 2
          ? null
          : NavigationBar(selectedIndex: _tab, onDestinationSelected: (i) => setState(() => _tab = i), destinations: [for (final t in tabs) NavigationDestination(icon: Icon(t.icon), label: t.label)]),
      floatingActionButton: _job.can('order.create') ? FloatingActionButton.extended(onPressed: () => _takeOrder(null), label: const Text('Takeaway order'), icon: const Icon(Icons.add)) : null,
    );
  }

  Widget _tables() => Live<(List<DiningTable>, List<Order>)>(
        key: ValueKey('tables-${_branch.id}'),
        every: const Duration(seconds: 5),
        load: () async {
          final [tables, orders] = await Future.wait([_job.api.get('/tables?branchId=${_branch.id}'), if (_job.can('order.view')) _job.api.get('/orders?live=true&limit=100&branchId=${_branch.id}') else Future.value(const <Object?>[])]);
          return ((tables! as List<Object?>).cast<Json>().map(DiningTable.from).where((t) => t.active).toList(), Order.all(orders));
        },
        builder: (context, data, reload) {
          final (tables, orders) = data;
          if (tables.isEmpty) return const Center(child: Text('This branch has no tables yet.'));
          return RefreshIndicator(
            onRefresh: reload,
            child: GridView(
              // Tiles grow with the text size the person chose.
              gridDelegate: SliverGridDelegateWithMaxCrossAxisExtent(maxCrossAxisExtent: 200, mainAxisExtent: 24 + MediaQuery.textScalerOf(context).scale(96), mainAxisSpacing: 12, crossAxisSpacing: 12),
              padding: const EdgeInsets.fromLTRB(Tokens.spaceMd, Tokens.spaceMd, Tokens.spaceMd, 96),
              children: [
                for (final t in tables)
                  _TableTile(table: t, orders: orders.where((o) => o.tableLabel == t.label).toList(), onTap: () async {
                    await _openTable(t, orders.where((o) => o.tableLabel == t.label).toList());
                    await reload();
                  }),
              ],
            ),
          );
        },
      );

  Future<void> _openTable(DiningTable t, List<Order> orders) async {
    final choice = await showModalBottomSheet<String>(
      context: context,
      builder: (context) => SafeArea(
        child: ListView(shrinkWrap: true, children: [
          Padding(padding: const EdgeInsets.all(Tokens.spaceMd), child: Text('Table ${t.label}', style: Theme.of(context).textTheme.titleLarge)),
          for (final o in orders) ListTile(title: Text('${statusWords[o.status]}, ${o.number}'), subtitle: Text(o.lines.map((l) => '${l.quantity} × ${l.name}').join(', '))),
          if (_job.can('order.create')) ListTile(leading: const Icon(Icons.add), title: const Text('New order'), onTap: () => Navigator.pop(context, 'order')),
          if (_job.can('order.advance') && t.seated) ListTile(leading: const Icon(Icons.check), title: const Text('Guests have left'), onTap: () => Navigator.pop(context, 'clear')),
        ]),
      ),
    );
    if (choice == 'order') await _takeOrder(t);
    if (choice == 'clear') {
      try {
        await _job.api.post('/tables/${t.id}/clear');
      } on ApiException catch (e) {
        if (mounted) showProblem(context, e.message);
      }
    }
  }
}

class _TableTile extends StatelessWidget {
  const _TableTile({required this.table, required this.orders, required this.onTap});

  final DiningTable table;
  final List<Order> orders;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final dark = Theme.of(context).brightness == Brightness.dark;
    final c = dark ? AppColors.dark : AppColors.light;
    final ready = orders.any((o) => o.status == 'READY');
    // The word carries the meaning; the colour only helps to find it.
    final word = ready ? 'Food ready' : orders.isNotEmpty ? 'In kitchen' : table.seated ? 'Seated' : 'Free';
    final ink = ready ? c.onReady : c.ink;
    return Material(
      color: ready ? c.ready : c.surface,
      shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(Tokens.radiusCard), side: BorderSide(color: ready ? c.ready : c.line)),
      clipBehavior: Clip.antiAlias,
      child: InkWell(
        onTap: onTap,
        child: Padding(
          padding: const EdgeInsets.all(12),
          child: Column(crossAxisAlignment: CrossAxisAlignment.start, mainAxisAlignment: MainAxisAlignment.spaceBetween, children: [
            Text(table.label, maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(fontSize: Tokens.textTicket, fontWeight: FontWeight.w700, color: ink)),
            Text('$word, ${table.seats} seats', maxLines: 2, overflow: TextOverflow.ellipsis, style: TextStyle(fontWeight: FontWeight.w600, color: ink)),
          ]),
        ),
      ),
    );
  }
}
