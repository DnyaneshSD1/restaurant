import 'package:material_ui/material_ui.dart';

import '../../core/api/api_client.dart';
import '../../core/money.dart';
import '../../core/theme/tokens.dart';
import 'live.dart';
import 'models.dart';
import 'work_screen.dart';

/// The bell in the top bar: how many notices are unread. Tapping it opens them.
class NoticeBell extends StatelessWidget {
  const NoticeBell({super.key, required this.job});

  final Job job;

  @override
  Widget build(BuildContext context) => Live<int>(
    every: const Duration(seconds: 30),
    refreshOn: (m) => m.type == 'notice',
    load: () async => Notice.all(await job.api.get('/me/notifications?unread=true&limit=50')).length,
    builder: (context, unread, reload) => IconButton(
      tooltip: unread == 0 ? 'Notifications, none unread' : 'Notifications, ${unread >= 50 ? '50 or more' : unread} unread',
      icon: Badge(isLabelVisible: unread > 0, label: Text(unread >= 50 ? '50+' : '$unread'), child: const Icon(Icons.notifications_outlined)),
      onPressed: () async {
        await Navigator.of(context).push<void>(MaterialPageRoute(builder: (_) => NoticesScreen(job: job)));
        await reload();
      },
    ),
  );
}

class NoticesScreen extends StatelessWidget {
  const NoticesScreen({super.key, required this.job});

  final Job job;

  Future<void> _act(BuildContext context, Future<Object?> call, Future<void> Function() reload) async {
    try {
      await call;
    } on ApiException catch (e) {
      if (context.mounted) showProblem(context, e.message);
    }
    await reload();
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('Notifications')),
    body: Live<List<Notice>>(
      refreshOn: (m) => m.type == 'notice',
      load: () async => Notice.all(await job.api.get('/me/notifications?limit=30')),
      builder: (context, notices, reload) => notices.isEmpty
          ? const Center(
              child: Padding(
                padding: EdgeInsets.all(Tokens.spaceLg),
                child: Text('Nothing yet. New orders, ready food and bill requests appear here.', textAlign: TextAlign.center),
              ),
            )
          : ListView(
              children: [
                if (notices.any((n) => !n.read))
                  Padding(
                    padding: const EdgeInsets.all(Tokens.spaceMd),
                    child: FilledButton(onPressed: () => _act(context, job.api.post('/me/notifications/read-all'), reload), child: const Text('Mark all as read')),
                  ),
                for (final n in notices)
                  ListTile(
                    title: Text(n.title, style: TextStyle(fontWeight: n.read ? FontWeight.w400 : FontWeight.w700)),
                    subtitle: Text('${n.body}\n${TimeOfDay.fromDateTime(n.at.toLocal()).format(context)}'),
                    isThreeLine: true,
                    trailing: n.read
                        ? null
                        : TextButton(
                            onPressed: () => _act(context, job.api.post('/me/notifications/${n.id}/read'), reload),
                            child: Text('Read', semanticsLabel: 'Mark ${n.title} as read'),
                          ),
                  ),
              ],
            ),
    ),
  );
}

/// Finds a dish fast when a guest asks: price, diet, allergens and whether it is available now.
class MenuSearch extends StatefulWidget {
  const MenuSearch({super.key, required this.job, required this.branchId});

  final Job job;
  final String branchId;

  @override
  State<MenuSearch> createState() => _MenuSearchState();
}

class _MenuSearchState extends State<MenuSearch> {
  final _text = TextEditingController();

  @override
  void dispose() {
    _text.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => Live<List<Dish>>(
    load: () async => [for (final c in MenuCategory.all(await widget.job.api.get('/branches/${widget.branchId}/menu'))) ...c.items],
    builder: (context, dishes, reload) {
      final term = _text.text.trim().toLowerCase();
      final found = term.length < 2 ? const <Dish>[] : dishes.where((d) => d.name.toLowerCase().contains(term)).take(20).toList();
      final c = Theme.of(context).brightness == Brightness.dark ? AppColors.dark : AppColors.light;
      return ListView(
        padding: const EdgeInsets.all(Tokens.spaceMd),
        children: [
          TextField(
            controller: _text,
            decoration: const InputDecoration(labelText: 'Dish name', helperText: 'Type at least two letters.', prefixIcon: Icon(Icons.search)),
            onChanged: (_) => setState(() {}),
          ),
          if (term.length >= 2 && found.isEmpty)
            Padding(
              padding: const EdgeInsets.only(top: Tokens.spaceMd),
              child: Text('No dish matches “${_text.text.trim()}”.'),
            ),
          for (final d in found)
            ListTile(
              title: Text(d.name),
              subtitle: Text([d.diet, if (d.allergens.isNotEmpty) 'Allergens: ${d.allergens.join(', ')}'].join('. ')),
              trailing: Column(
                mainAxisAlignment: MainAxisAlignment.center,
                crossAxisAlignment: CrossAxisAlignment.end,
                children: [
                  Text(formatMoney(d.price)),
                  Text(
                    d.available ? 'Available' : 'Not available now',
                    style: TextStyle(fontWeight: FontWeight.w600, color: d.available ? c.ready : c.danger),
                  ),
                ],
              ),
            ),
        ],
      );
    },
  );
}
