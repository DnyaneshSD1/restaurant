import 'package:flutter/foundation.dart';
import 'package:url_launcher/url_launcher.dart';

/// Opens a link outside the app: a phone call, the map, or Razorpay's payment page. Tests swap it for a fake.
@visibleForTesting
Future<bool> Function(Uri) openLink = (uri) => launchUrl(uri, mode: LaunchMode.externalApplication);

/// For the app's own screens.
Future<bool> openOutside(Uri uri) => openLink(uri);
