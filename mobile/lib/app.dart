import 'package:material_ui/material_ui.dart';

import 'core/theme/app_theme.dart';

/// Shared shell. Each app passes its own first screen.
class PlatformApp extends StatelessWidget {
  const PlatformApp({super.key, required this.title, required this.home});

  final String title;
  final Widget home;

  @override
  Widget build(BuildContext context) => MaterialApp(
        title: title,
        theme: appTheme(Brightness.light),
        darkTheme: appTheme(Brightness.dark),
        home: home,
      );
}

/// First screen until sign-in arrives in Phase 2.
class StartScreen extends StatelessWidget {
  const StartScreen({super.key, required this.heading});

  final String heading;

  @override
  Widget build(BuildContext context) => Scaffold(
        body: SafeArea(child: Center(child: Text(heading, style: Theme.of(context).textTheme.headlineMedium))),
      );
}
