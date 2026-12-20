import 'package:flutter/foundation.dart';

import '../api/api_client.dart';

/// Customers and staff use different apps built from this code. Each offers only its own places.
enum AppKind { customer, staff }

class Experience {
  const Experience({required this.kind, required this.homeScreen, this.tenantId, this.restaurantName, this.role});

  Experience.from(Json j)
      : kind = j['kind']! as String,
        homeScreen = j['homeScreen']! as String,
        tenantId = j['tenantId'] as String?,
        restaurantName = j['restaurantName'] as String?,
        role = j['role'] as String?;

  final String kind;
  final String homeScreen;
  final String? tenantId;
  final String? restaurantName;
  final String? role;

  bool fits(AppKind app) => kind == (app == AppKind.staff ? 'STAFF' : 'CUSTOMER');
}

sealed class SessionState {
  const SessionState();
}

/// Looking for a saved session at launch.
class Starting extends SessionState {
  const Starting();
}

/// A saved session exists, but the server could not be reached to resume it.
class Unreachable extends SessionState {
  const Unreachable();
}

class SignedOut extends SessionState {
  const SignedOut();
}

class NeedsSecondStep extends SessionState {
  const NeedsSecondStep(this.challengeId);
  final String challengeId;
}

class Choosing extends SessionState {
  const Choosing(this.places);
  final List<Experience> places;
}

class SignedIn extends SessionState {
  const SignedIn(this.place);
  final Experience place;
}

/// The one source of truth for who is signed in. Screens listen to it and never keep tokens.
class Session extends ChangeNotifier {
  Session({required this.api, required this.app}) {
    api.onSessionEnded = () => _set(const SignedOut());
  }

  final ApiClient api;
  final AppKind app;

  SessionState _state = const Starting();
  SessionState get state => _state;

  void _set(SessionState next) {
    _state = next;
    notifyListeners();
  }

  Future<void> resume() async {
    _set(const Starting());
    if (await api.tokens.read() == null) return _set(const SignedOut());
    try {
      final result = await api.refresh();
      final place = result['experience'];
      // A session left half-way through choosing has no place yet, so start again.
      place is Json ? _set(SignedIn(Experience.from(place))) : await signOut();
    } on ApiException catch (e) {
      if (!e.isSignedOut) _set(const Unreachable());
    }
  }

  /// Returns how many seconds must pass before another code can be sent.
  Future<int> sendCode(String phone) async {
    final sent = await api.post('/auth/codes', {'phone': phone, 'purpose': 'SIGN_IN'}) as Json;
    return sent['resendInSeconds']! as int;
  }

  Future<void> verifyCode(String phone, String code) async => _proceed(await api.post('/auth/codes/verify', {'phone': phone, 'code': code}) as Json);

  Future<void> signInStaff(String phone, String password) async => _proceed(await api.post('/auth/staff', {'phone': phone, 'password': password}) as Json);

  Future<void> secondStep(String challengeId, String code) async => _proceed(await api.post('/auth/mfa', {'challengeId': challengeId, 'code': code}) as Json);

  Future<void> choose(Experience place) async =>
      _proceed(await api.post('/auth/experience', {'kind': place.kind, if (place.tenantId != null) 'tenantId': place.tenantId}) as Json);

  Future<void> _proceed(Json result) async {
    if (result['mfaChallengeId'] case final String id) return _set(NeedsSecondStep(id));
    await api.remember(result);
    if (result['experiences'] case final List<Object?> all) {
      final mine = all.cast<Json>().map(Experience.from).where((e) => e.fits(app)).toList();
      // This app has one sort of place, so a single match needs no question.
      if (mine.length == 1) return choose(mine.first);
      if (mine.isNotEmpty) return _set(Choosing(mine));
      return _noPlaceHere();
    }
    final place = Experience.from(result['experience']! as Json);
    return place.fits(app) ? _set(SignedIn(place)) : _noPlaceHere();
  }

  Future<void> _noPlaceHere() async {
    await signOut();
    throw ApiException('NO_PLACE', app == AppKind.staff ? 'This number has no job at a restaurant. Ask your manager to invite you.' : 'This account cannot order food.');
  }

  /// Leaves this phone at once, even offline: nobody should be stuck signed in on a shared device.
  Future<void> signOut() async {
    final token = await api.tokens.read();
    await api.forget();
    _set(const SignedOut());
    if (token == null) return;
    try {
      await api.post('/auth/sign-out', {'refreshToken': token});
    } on ApiException {
      // The token is gone from this phone. The server's copy ends on its own after 30 days unused.
    }
  }
}
