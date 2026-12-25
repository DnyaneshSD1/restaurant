import 'package:material_ui/material_ui.dart';

import '../../core/api/api_client.dart';
import '../../core/live/live_updates.dart';
import '../../core/session/session.dart';
import '../../core/theme/tokens.dart';
import 'bills_screen.dart';
import 'deliveries_screen.dart';
import 'kitchen_screen.dart';
import 'live.dart';
import 'models.dart';
import 'notices.dart';
import 'order_list.dart';
import 'stock_screen.dart';
import 'take_order_screen.dart';
import 'today_screen.dart';

/// What this person may do here, and where. The server checks every action again.
class Job {
  Job(this.api, Json me, this.branches, [Json? plan])
    : _permissions = (me['permissions']! as List<Object?>).cast<String>().toSet(),
      subscription = plan?['subscriptionStatus'] as String?,
      _features = {
        for (final f in ((plan?['features'] as List<Object?>?) ?? const []).cast<Json>())
          if (f['included'] == true) f['feature']! as String,
      };

  final ApiClient api;
  final List<Branch> branches;
  final Set<String> _permissions;
  final Set<String> _features;

  /// TRIAL, ACTIVE, GRACE or EXPIRED; null if it could not be read.
  final String? subscription;

  bool can(String permission) => _permissions.contains(permission);

  /// Whether the plan includes a feature. Screens use it to choose what to show; the server decides.
  bool includes(String feature) => _features.contains(feature);

  static Future<Job> load(ApiClient api) async {
    final [me, branches] = await Future.wait([api.get('/me'), api.get('/branches')]);
    Json? plan;
    try {
      plan = await api.get('/me/entitlements') as Json?;
    } on Object {
      plan = null; // the screens still work; plan-only tabs stay hidden
    }
    return Job(api, me! as Json, (branches! as List<Object?>).cast<Json>().map(Branch.from).where((b) => b.open).toList(), plan);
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
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    spacing: Tokens.spaceMd,
                    children: [
                      const Text('None of your branches is open.'),
                      FilledButton(onPressed: reload, child: const Text('Check again')),
                    ],
                  ),
                ),
              ),
            )
          : _Work(session: session, place: place, job: job),
    ),
  );
}

AppBar _bar(Experience place, Session session, {PreferredSizeWidget? bottom, Job? job}) => AppBar(
  title: Text(place.restaurantName ?? ''),
  bottom: bottom,
  actions: [
    if (job != null) NoticeBell(job: job),
    TextButton(onPressed: session.signOut, child: const Text('Sign out')),
  ],
);

class _Work extends StatefulWidget {
  const _Work({required this.session, required this.place, required this.job});

  final Session session;
  final Experience place;
  final Job job;

  @override
  State<_Work> createState() => _WorkState();
}

class _WorkState extends State<_Work> with WidgetsBindingObserver {
  late Branch _branch = widget.job.branches.first;
  int _tab = 0;
  late final LiveUpdates _live = LiveUpdates(widget.job.api);

  Job get _job => widget.job;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _live.start();
  }

  // A phone in a pocket keeps no connection open; it catches up when opened again.
  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) _live.start();
    if (state == AppLifecycleState.paused) _live.stop();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _live.dispose();
    super.dispose();
  }

  Future<void> _takeOrder(DiningTable? table) => Navigator.of(context).push<void>(
    MaterialPageRoute(
      builder: (_) => TakeOrderScreen(job: _job, branchId: _branch.id, table: table),
    ),
  );

  @override
  Widget build(BuildContext context) {
    final tabs = [
      if (_job.can('report.basic') && _job.includes('dashboard.basic'))
        (icon: Icons.insights_outlined, label: 'Today', body: TodayScreen(key: ValueKey('today-${_branch.id}'), job: _job, branchId: _branch.id)),
      if (_job.can('delivery.perform') && !_job.can('table.view')) (icon: Icons.delivery_dining_outlined, label: 'Deliveries', body: DeliveriesScreen(job: _job)),
      if (_job.can('table.view')) (icon: Icons.table_restaurant_outlined, label: 'Tables', body: _tables()),
      if (_job.can('kitchen.view')) (icon: Icons.soup_kitchen_outlined, label: 'Kitchen', body: KitchenScreen(key: ValueKey('kitchen-${_branch.id}'), job: _job, branchId: _branch.id)),
      if (_job.can('order.view')) (icon: Icons.receipt_long_outlined, label: 'Orders', body: OrderList(key: ValueKey(_branch.id), job: _job, branchId: _branch.id)),
      if (_job.can('bill.view') && _job.can('payment.collect') && _job.includes('payments.online'))
        (icon: Icons.payments_outlined, label: 'Bills', body: BillsScreen(key: ValueKey('bills-${_branch.id}'), job: _job, branchId: _branch.id)),
      if (_job.can('inventory.view')) (icon: Icons.inventory_2_outlined, label: 'Stock', body: StockScreen(key: ValueKey('stock-${_branch.id}'), job: _job, branchId: _branch.id)),
      if (_job.can('menu.view')) (icon: Icons.search, label: 'Menu', body: MenuSearch(key: ValueKey('menu-${_branch.id}'), job: _job, branchId: _branch.id)),
    ];
    if (_tab >= tabs.length) _tab = 0;
    return LiveScope(
      updates: _live,
      child: Scaffold(
        appBar: _bar(
          widget.place,
          widget.session,
          job: _job,
          bottom: _job.branches.length < 2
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
        body: Column(
          children: [
            if (_job.subscription == 'GRACE' || _job.subscription == 'EXPIRED') SubscriptionBanner(status: _job.subscription!, owner: _job.can('subscription.manage')),
            Expanded(child: tabs.isEmpty ? const Center(child: Text('You have no work screens yet. Ask your manager.')) : tabs[_tab].body),
          ],
        ),
        bottomNavigationBar: tabs.length < 2
            ? null
            : NavigationBar(
                selectedIndex: _tab,
                onDestinationSelected: (i) => setState(() => _tab = i),
                destinations: [for (final t in tabs) NavigationDestination(icon: Icon(t.icon), label: t.label)],
              ),
        floatingActionButton: _job.can('order.create') && tabs.isNotEmpty && !{'Today', 'Menu', 'Kitchen', 'Stock', 'Deliveries', 'Bills'}.contains(tabs[_tab].label)
            ? FloatingActionButton.extended(onPressed: () => _takeOrder(null), label: const Text('Takeaway order'), icon: const Icon(Icons.add))
            : null,
      ),
    );
  }

  Widget _tables() => Live<(List<DiningTable>, List<Order>)>(
    key: ValueKey('tables-${_branch.id}'),
    every: const Duration(seconds: 5),
    refreshOn: (m) => m.type == 'order' || m.type == 'bill',
    load: () async {
      final [tables, orders] = await Future.wait([
        _job.api.get('/tables?branchId=${_branch.id}'),
        if (_job.can('order.view')) _job.api.get('/orders?live=true&limit=100&branchId=${_branch.id}') else Future.value(const <Object?>[]),
      ]);
      final list = (tables! as List<Object?>).cast<Json>().map(DiningTable.from).where((t) => t.active).toList()
        // The tables this person looks after come first.
        ..sort((a, b) => a.mine == b.mine ? 0 : (a.mine ? -1 : 1));
      return (list, Order.all(orders));
    },
    builder: (context, data, reload) {
      final (tables, orders) = data;
      if (tables.isEmpty) return const Center(child: Text('This branch has no tables yet.'));
      final ready = orders.where((o) => o.status == 'READY').toList();
      return RefreshIndicator(
        onRefresh: reload,
        child: CustomScrollView(
          slivers: [
            if (ready.isNotEmpty)
              SliverToBoxAdapter(
                child: Semantics(
                  liveRegion: true,
                  child: Padding(
                    padding: const EdgeInsets.fromLTRB(Tokens.spaceMd, Tokens.spaceMd, Tokens.spaceMd, 0),
                    child: Text(
                      'Ready to serve: ${ready.map((o) => o.place).join(', ')}',
                      style: const TextStyle(fontSize: Tokens.textLarge, fontWeight: FontWeight.w700),
                    ),
                  ),
                ),
              ),
            SliverPadding(
              padding: const EdgeInsets.fromLTRB(Tokens.spaceMd, Tokens.spaceMd, Tokens.spaceMd, 96),
              sliver: SliverGrid(
                // Tiles grow with the text size the person chose.
                gridDelegate: SliverGridDelegateWithMaxCrossAxisExtent(
                  maxCrossAxisExtent: 200,
                  mainAxisExtent: 24 + MediaQuery.textScalerOf(context).scale(96),
                  mainAxisSpacing: 12,
                  crossAxisSpacing: 12,
                ),
                delegate: SliverChildListDelegate([
                  for (final t in tables)
                    _TableTile(
                      table: t,
                      orders: orders.where((o) => o.tableLabel == t.label).toList(),
                      onTap: () async {
                        await _openTable(t, orders.where((o) => o.tableLabel == t.label).toList());
                        await reload();
                      },
                    ),
                ]),
              ),
            ),
          ],
        ),
      );
    },
  );

  Future<void> _openTable(DiningTable t, List<Order> orders) async {
    final choice = await showModalBottomSheet<String>(
      context: context,
      builder: (context) => SafeArea(
        child: ListView(
          shrinkWrap: true,
          children: [
            Padding(
              padding: const EdgeInsets.all(Tokens.spaceMd),
              child: Text('Table ${t.label}', style: Theme.of(context).textTheme.titleLarge),
            ),
            for (final o in orders) ListTile(title: Text('${statusWords[o.status]}, ${o.number}'), subtitle: Text(o.lines.map((l) => '${l.quantity} × ${l.name}').join(', '))),
            if (_job.can('order.create')) ListTile(leading: const Icon(Icons.add), title: const Text('New order'), onTap: () => Navigator.pop(context, 'order')),
            if (_job.can('bill.request') && orders.isNotEmpty)
              t.wantsBill
                  ? const ListTile(leading: Icon(Icons.receipt_outlined), title: Text('The till has been asked for the bill'))
                  : ListTile(leading: const Icon(Icons.receipt_outlined), title: const Text('Ask the till for the bill'), onTap: () => Navigator.pop(context, 'bill')),
            if (_job.can('order.advance') && t.seated) ListTile(leading: const Icon(Icons.check), title: const Text('Guests have left'), onTap: () => Navigator.pop(context, 'clear')),
          ],
        ),
      ),
    );
    if (choice == 'order') await _takeOrder(t);
    if (choice == 'bill') {
      try {
        await _job.api.post('/orders/${orders.first.id}/bill-request');
        if (mounted) showProblem(context, 'The till has been told.');
      } on ApiException catch (e) {
        if (mounted) showProblem(context, e.message);
      }
    }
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
    final bill = table.wantsBill;
    // The word carries the meaning; the colour only helps to find it.
    final word = bill
        ? 'Wants bill'
        : ready
        ? 'Food ready'
        : orders.isNotEmpty
        ? 'In kitchen'
        : table.seated
        ? 'Seated'
        : 'Free';
    final ink = bill
        ? c.onNewOrder
        : ready
        ? c.onReady
        : c.ink;
    final fill = bill
        ? c.newOrder
        : ready
        ? c.ready
        : c.surface;
    return Material(
      color: fill,
      shape: RoundedRectangleBorder(
        borderRadius: BorderRadius.circular(Tokens.radiusCard),
        side: BorderSide(color: bill || ready ? fill : c.line),
      ),
      clipBehavior: Clip.antiAlias,
      child: InkWell(
        onTap: onTap,
        child: Padding(
          padding: const EdgeInsets.all(12),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            mainAxisAlignment: MainAxisAlignment.spaceBetween,
            children: [
              Text(
                table.mine ? '${table.label} · Yours' : table.label,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: TextStyle(fontSize: Tokens.textTicket, fontWeight: FontWeight.w700, color: ink),
              ),
              Text(
                '$word, ${table.seats} seats',
                maxLines: 2,
                overflow: TextOverflow.ellipsis,
                style: TextStyle(fontWeight: FontWeight.w600, color: ink),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

/// Everyone sees when the subscription is unpaid or has ended. Paying happens on the website.
class SubscriptionBanner extends StatelessWidget {
  const SubscriptionBanner({super.key, required this.status, required this.owner});

  final String status;
  final bool owner;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Semantics(
      liveRegion: true,
      child: Container(
        width: double.infinity,
        color: scheme.errorContainer,
        padding: const EdgeInsets.all(Tokens.spaceMd),
        child: Text(
          '${status == 'GRACE' ? 'The subscription renewal is unpaid. New orders will stop soon.' : 'The subscription has ended. New orders have stopped; open orders and bills can still be finished.'} '
          '${owner ? 'Pay the open invoice on the website, under Subscription.' : 'The owner can renew it.'}',
          style: TextStyle(color: scheme.onErrorContainer, fontWeight: FontWeight.w600),
        ),
      ),
    );
  }
}
