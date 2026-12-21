import 'package:material_ui/material_ui.dart';

import 'tokens.dart';

/// Material 3 coloured only from the shared tokens.
ThemeData appTheme(Brightness brightness) {
  final c = brightness == Brightness.light ? AppColors.light : AppColors.dark;
  final scheme = ColorScheme(
    brightness: brightness,
    primary: c.accent,
    onPrimary: c.onAccent,
    secondary: c.accepted,
    onSecondary: c.onAccepted,
    error: c.danger,
    onError: c.onDanger,
    surface: c.surface,
    onSurface: c.ink,
    outline: c.line,
  );
  return ThemeData(
    colorScheme: scheme,
    scaffoldBackgroundColor: c.bg,
    filledButtonTheme: FilledButtonThemeData(
      style: FilledButton.styleFrom(
        minimumSize: const Size(Tokens.touchMinimum, Tokens.touchMinimum),
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(Tokens.radiusControl)),
      ),
    ),
  );
}
