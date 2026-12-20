import 'package:flutter_secure_storage/flutter_secure_storage.dart';

/// Keeps the refresh token between launches. The access token stays in memory only.
abstract interface class TokenStore {
  Future<String?> read();
  Future<void> write(String token);
  Future<void> clear();
}

/// The Android Keystore or the iOS Keychain. On iOS the token stays on this device and out of backups.
class SecureTokenStore implements TokenStore {
  const SecureTokenStore();

  static const _key = 'refresh_token';
  static const _storage = FlutterSecureStorage(iOptions: IOSOptions(accessibility: KeychainAccessibility.first_unlock_this_device));

  @override
  Future<String?> read() => _storage.read(key: _key);
  @override
  Future<void> write(String token) => _storage.write(key: _key, value: token);
  @override
  Future<void> clear() => _storage.delete(key: _key);
}
