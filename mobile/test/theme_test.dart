import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:platform_mobile/core/theme/app_theme.dart';
import 'package:platform_mobile/core/theme/tokens.dart';

void main() {
  test('both themes use the shared tokens', () {
    expect(appTheme(Brightness.light).colorScheme.primary, AppColors.light.accent);
    expect(appTheme(Brightness.dark).colorScheme.surface, AppColors.dark.surface);
  });
}
