/// Set at build time: flutter run --dart-define=API_ORIGIN=https://example.com
/// The default reaches a developer's machine from the Android emulator.
const apiOrigin = String.fromEnvironment('API_ORIGIN', defaultValue: 'http://10.0.2.2:8000');
