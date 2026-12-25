import 'dart:async';

import 'package:app_links/app_links.dart';
import 'package:http/http.dart' as http;
import 'package:material_ui/material_ui.dart';

import 'core/api/api_client.dart';
import 'core/api/token_store.dart';
import 'core/config/config.dart';
import 'core/session/session.dart';
import 'core/theme/app_theme.dart';
import 'features/customer/customer_home.dart';
import 'features/sign_in/form_kit.dart';
import 'features/sign_in/sign_in_screen.dart';
import 'features/work/work_screen.dart';

void runPlatformApp(AppKind app) {
  WidgetsFlutterBinding.ensureInitialized();
  final session = Session(
    app: app,
    api: ApiClient(origin: apiOrigin, client: http.Client(), tokens: const SecureTokenStore()),
  );
  unawaited(session.resume());
  // Only the customer app claims table codes and restaurant links.
  runApp(PlatformApp(session: session, links: app == AppKind.customer ? AppLinks().uriLinkStream : null));
}

/// Shows the one screen that fits the state of the session.
class PlatformApp extends StatelessWidget {
  const PlatformApp({super.key, required this.session, this.links});

  final Session session;
  final Stream<Uri>? links;

  @override
  Widget build(BuildContext context) => MaterialApp(
    title: session.app == AppKind.staff ? 'Restaurant staff' : 'Restaurant',
    theme: appTheme(Brightness.light),
    darkTheme: appTheme(Brightness.dark),
    home: ListenableBuilder(
      listenable: session,
      builder: (context, _) => switch (session.state) {
        Starting() => const Scaffold(
          body: Center(child: CircularProgressIndicator(semanticsLabel: 'Starting')),
        ),
        Unreachable() => SignInPage(
          title: 'No connection',
          children: [
            const Text('You are still signed in, but we cannot reach the server.'),
            FilledButton(onPressed: session.resume, child: const Text('Try again')),
            TextButton(onPressed: session.signOut, child: const Text('Sign out')),
          ],
        ),
        SignedOut() => SignInScreen(session: session),
        NeedsSecondStep(:final challengeId) => SecondStepScreen(session: session, challengeId: challengeId),
        Choosing(:final places) => ChooseScreen(session: session, places: places),
        SignedIn(:final place) when session.app == AppKind.staff => WorkScreen(key: ValueKey(place.tenantId), session: session, place: place),
        SignedIn() => CustomerHome(session: session, links: links),
      },
    ),
  );
}
