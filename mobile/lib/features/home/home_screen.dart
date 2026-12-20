import 'package:material_ui/material_ui.dart';

import '../../core/session/session.dart';
import '../../core/theme/tokens.dart';

/// Where people land after sign-in until their own screens arrive: the menu in Phase 7, work screens in Phase 4.
class HomeScreen extends StatelessWidget {
  const HomeScreen({super.key, required this.session, required this.place});

  final Session session;
  final Experience place;

  @override
  Widget build(BuildContext context) {
    final staff = session.app == AppKind.staff;
    return Scaffold(
      appBar: AppBar(
        title: Text(staff ? place.restaurantName ?? '' : 'Welcome'),
        actions: [TextButton(onPressed: session.signOut, child: const Text('Sign out'))],
      ),
      body: Padding(
        padding: const EdgeInsets.all(Tokens.spaceLg),
        child: Text(
          staff ? 'You are signed in as ${place.role}. Your work screens are not open yet.' : 'You are signed in. Ordering is not open yet.',
          style: Theme.of(context).textTheme.bodyLarge,
        ),
      ),
    );
  }
}
