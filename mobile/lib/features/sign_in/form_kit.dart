import 'package:material_ui/material_ui.dart';

import '../../core/api/api_client.dart';
import '../../core/theme/tokens.dart';

/// A centred column that scrolls when the keyboard or large text needs the room.
class SignInPage extends StatelessWidget {
  const SignInPage({super.key, required this.title, required this.children, this.onBack});

  final String title;
  final List<Widget> children;
  final VoidCallback? onBack;

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: onBack == null ? null : AppBar(leading: BackButton(onPressed: onBack)),
    body: SafeArea(
      child: Center(
        child: SingleChildScrollView(
          padding: const EdgeInsets.all(Tokens.spaceLg),
          child: ConstrainedBox(
            constraints: const BoxConstraints(maxWidth: 420),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              spacing: Tokens.spaceMd,
              children: [
                Semantics(header: true, child: Text(title, style: Theme.of(context).textTheme.headlineMedium)),
                ...children,
              ],
            ),
          ),
        ),
      ),
    ),
  );
}

/// Runs an action once at a time and keeps what went wrong, for every sign-in form.
mixin Submitting<T extends StatefulWidget> on State<T> {
  bool busy = false;
  String? problem;
  Map<String, String> fieldProblems = const {};

  Future<void> submit(Future<void> Function() action) async {
    if (busy) return;
    setState(() {
      busy = true;
      problem = null;
      fieldProblems = const {};
    });
    try {
      await action();
    } on ApiException catch (e) {
      if (mounted) {
        setState(() {
          fieldProblems = e.fields;
          problem = e.fields.isEmpty ? e.message : null;
        });
      }
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  Widget get problemBox => problem == null
      ? const SizedBox.shrink()
      : Semantics(
          liveRegion: true,
          child: Text(
            problem!,
            style: TextStyle(color: Theme.of(context).colorScheme.error, fontWeight: FontWeight.w600),
          ),
        );

  Widget submitButton(String label, VoidCallback onPressed) => FilledButton(
    onPressed: busy ? null : onPressed,
    child: busy ? const SizedBox.square(dimension: 22, child: CircularProgressIndicator(strokeWidth: 3, semanticsLabel: 'Please wait')) : Text(label),
  );
}
