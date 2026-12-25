import '../../core/api/api_client.dart';

List<T> _list<T>(Object? json, T Function(Json) read) => (json as List<Object?>? ?? const []).cast<Json>().map(read).toList();

class PublicBranch {
  PublicBranch.from(Json j)
    : id = j['id']! as String,
      name = j['name']! as String,
      line1 = j['line1']! as String,
      city = j['city']! as String,
      open = j['open']! as bool,
      takeaway = j['takeaway']! as bool,
      delivery = j['delivery']! as bool;
  final String id, name, line1, city;
  final bool open, takeaway, delivery;
}

/// A restaurant's own page.
class Storefront {
  Storefront.from(Json j)
    : slug = j['slug']! as String,
      name = j['name']! as String,
      cuisines = (j['cuisines'] as List<Object?>? ?? const []).cast<String>(),
      rating = (j['rating'] as num?)?.toDouble(),
      ratingCount = j['ratingCount']! as int,
      branches = _list(j['branches'], PublicBranch.from),
      payOnline = j['payOnline']! as bool;
  final String slug, name;
  final List<String> cuisines;
  final double? rating;
  final int ratingCount;
  final List<PublicBranch> branches;
  final bool payOnline;
}

class Step {
  Step.from(Json j) : status = j['status']! as String, at = DateTime.parse(j['at']! as String);
  final String status;
  final DateTime at;
}

/// One order as its customer follows it. Money is paise.
class Tracking {
  Tracking.from(Json j)
    : id = j['id']! as String,
      number = j['number']! as String,
      status = j['status']! as String,
      reason = j['statusReason'] as String?,
      fulfilment = j['fulfilment']! as String,
      restaurant = j['restaurantName']! as String,
      slug = j['slug']! as String,
      branch = j['branchName']! as String,
      table = j['tableLabel'] as String?,
      steps = _list(j['steps'], Step.from),
      lines = _list(j['lines'], (l) => (name: l['name']! as String, quantity: l['quantity']! as int, total: l['total']! as int)),
      total = j['total']! as int,
      paid = j['paid']! as int,
      due = j['due']! as int,
      canPayOnline = j['canPayOnline']! as bool,
      canCancel = j['canCancel'] as bool? ?? false,
      canReview = j['canReview']! as bool,
      version = j['version'] as int? ?? 0,
      promisedAt = j['promisedAt'] == null ? null : DateTime.parse(j['promisedAt']! as String),
      partner = j['partnerName'] as String?,
      review = j['review'] == null ? null : (rating: (j['review']! as Json)['rating']! as int, body: (j['review']! as Json)['body'] as String?);
  final String id, number, status, fulfilment, restaurant, slug, branch;
  final String? reason, table, partner;
  final List<Step> steps;
  final List<({String name, int quantity, int total})> lines;
  final int total, paid, due, version;
  final bool canPayOnline, canCancel, canReview;
  final DateTime? promisedAt;
  final ({int rating, String? body})? review;
  bool get ended => const {'COMPLETED', 'DELIVERED', 'CANCELLED', 'REJECTED', 'REFUNDED'}.contains(status);
}

/// A line in the customer's history, at any restaurant.
class PastOrder {
  PastOrder.from(Json j)
    : id = j['id']! as String,
      status = j['status']! as String,
      fulfilment = j['fulfilment']! as String,
      total = j['total']! as int,
      createdAt = DateTime.parse(j['createdAt']! as String),
      restaurant = j['restaurantName']! as String,
      branch = j['branchName']! as String,
      reviewed = j['reviewed']! as bool,
      items = j['items']! as int;
  final String id, status, fulfilment, restaurant, branch;
  final int total, items;
  final DateTime createdAt;
  final bool reviewed;
}

class SavedAddress {
  SavedAddress.from(Json j)
    : id = j['id']! as String,
      label = j['label'] as String?,
      line1 = (j['address']! as Json)['line1']! as String,
      line2 = (j['address']! as Json)['line2'] as String?,
      city = (j['address']! as Json)['city']! as String,
      pinCode = (j['address']! as Json)['pinCode']! as String;
  final String id, line1, city, pinCode;
  final String? label, line2;
  String get oneLine => [line1, ?line2, city, pinCode].join(', ');
}
