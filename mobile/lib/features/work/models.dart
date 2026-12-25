import 'dart:math';

import '../../core/api/api_client.dart';

List<T> _list<T>(Object? json, T Function(Json) read) => (json as List<Object?>? ?? const []).cast<Json>().map(read).toList();

class Branch {
  Branch.from(Json j) : id = j['id']! as String, name = j['name']! as String, open = j['status'] == 'OPEN';
  final String id, name;
  final bool open;
}

class DiningTable {
  DiningTable.from(Json j)
    : id = j['id']! as String,
      branchId = j['branchId']! as String,
      label = j['label']! as String,
      seats = j['seats']! as int,
      active = j['active']! as bool,
      seated = j['openSessionId'] != null,
      wantsBill = j['billRequestedAt'] != null,
      mine = j['mine'] == true;
  final String id, branchId, label;
  final int seats;
  final bool active, seated, wantsBill, mine;
}

class Priced {
  Priced.from(Json j) : id = j['id']! as String, name = j['name']! as String, price = j['price']! as int, available = j['available'] as bool? ?? true;
  final String id, name;
  final int price;
  final bool available;
}

class AddonGroup {
  AddonGroup.from(Json j) : id = j['id']! as String, name = j['name']! as String, min = j['minChoices']! as int, max = j['maxChoices']! as int, addons = _list(j['addons'], Priced.from);
  final String id, name;
  final int min, max;
  final List<Priced> addons;
}

class Dish {
  Dish.from(Json j)
    : id = j['id']! as String,
      allergens = (j['allergens'] as List<Object?>? ?? const []).cast<String>(),
      name = j['name']! as String,
      diet = switch (j['diet']) {
        'VEG' => 'Veg',
        'EGG' => 'Egg',
        'VEGAN' => 'Vegan',
        _ => 'Non-veg',
      },
      price = j['price']! as int,
      available = j['available']! as bool,
      variants = _list(j['variants'], Priced.from),
      groups = _list(j['addonGroups'], AddonGroup.from);
  final String id, name, diet;
  final List<String> allergens;
  final int price;
  final bool available;
  final List<Priced> variants;
  final List<AddonGroup> groups;
  bool get needsChoice => variants.isNotEmpty || groups.isNotEmpty;
}

class MenuCategory {
  MenuCategory.from(Json j) : name = j['name']! as String, items = _list(j['items'], Dish.from);
  final String name;
  final List<Dish> items;
  static List<MenuCategory> all(Object? menu) => _list((menu! as Json)['categories'], MenuCategory.from);
}

class CartLine {
  CartLine(this.dish, {this.variant, this.addons = const [], this.quantity = 1, this.note = ''});
  final Dish dish;
  final Priced? variant;
  final List<Priced> addons;
  int quantity;
  String note;

  /// For showing only. The server works out the real price.
  int get unit => (variant?.price ?? dish.price) + addons.fold(0, (sum, a) => sum + a.price);
  String get details => [?variant?.name, for (final a in addons) a.name, if (note.isNotEmpty) note].join(', ');
  bool sameAs(CartLine o) => dish.id == o.dish.id && variant?.id == o.variant?.id && note == o.note && addons.map((a) => a.id).join() == o.addons.map((a) => a.id).join();
  Json toJson() => {
    'menuItemId': dish.id,
    'variantId': ?variant?.id,
    'addonIds': [for (final a in addons) a.id],
    'quantity': quantity,
    if (note.isNotEmpty) 'instructions': note,
  };
}

class OrderLine {
  OrderLine.from(Json j)
    : id = j['id'] as String? ?? '',
      name = j['name']! as String,
      quantity = j['quantity']! as int,
      choices = (j['choices']! as List<Object?>).cast<String>(),
      note = j['instructions'] as String?,
      prep = j['prep'] as String? ?? 'WAITING';
  final String id, name, prep;
  final int quantity;
  final List<String> choices;
  final String? note;
}

/// An order as the kitchen sees it.
class Ticket {
  Ticket.from(Json j)
    : orderId = j['orderId']! as String,
      number = j['number']! as String,
      place = j['place']! as String,
      status = j['status']! as String,
      rush = j['priority'] == 1,
      placedAt = DateTime.parse(j['placedAt']! as String),
      version = j['version']! as int,
      notes = j['notes'] as String?,
      next = (j['allowedNext'] as List<Object?>? ?? const []).cast<String>(),
      lines = _list(j['lines'], OrderLine.from);
  final String orderId, number, place, status;
  final bool rush;
  final DateTime placedAt;
  final int version;
  final String? notes;
  final List<String> next;
  final List<OrderLine> lines;
  static List<Ticket> all(Object? json) => _list(json, Ticket.from);
}

class Notice {
  Notice.from(Json j) : id = j['id']! as String, title = j['title']! as String, body = j['body']! as String, read = j['readAt'] != null, at = DateTime.parse(j['createdAt']! as String);
  final String id, title, body;
  final bool read;
  final DateTime at;
  static List<Notice> all(Object? json) => _list(json, Notice.from);
}

class Order {
  Order.from(Json j)
    : id = j['id']! as String,
      number = j['number']! as String,
      branchId = j['branchId']! as String,
      tableLabel = j['tableLabel'] as String?,
      status = j['status']! as String,
      total = j['total']! as int,
      version = j['version']! as int,
      next = (j['allowedNext']! as List<Object?>).cast<String>(),
      placedAt = DateTime.parse(j['createdAt']! as String),
      notes = j['notes'] as String?,
      source = j['source'] as String? ?? 'POS',
      externalRef = j['externalRef'] as String?,
      collectedBy = j['collectedBy'] as String?,
      lines = _list(j['lines'], OrderLine.from);
  final String id, number, branchId, status, source;
  final String? tableLabel, notes, externalRef, collectedBy;
  final int total, version;
  final List<String> next;
  final DateTime placedAt;
  final List<OrderLine> lines;

  /// A delivery app's order is called by the app and its own order ID, as the app's rider will ask for it.
  String get place => externalRef != null
      ? '${switch (source) {
          'ZOMATO' => 'Zomato',
          'SWIGGY' => 'Swiggy',
          _ => collectedBy?.replaceFirst(RegExp(r' rider$'), '') ?? 'App',
        }} $externalRef'
      : tableLabel == null
      ? 'Takeaway'
      : 'Table $tableLabel';

  /// Paid on a delivery app, so it needs no bill here.
  bool get fromApp => externalRef != null;
  bool get takesMore => status == 'CREATED' || status == 'CONFIRMED';
  static List<Order> all(Object? json) => _list(json, Order.from);
}

const statusWords = {
  'CREATED': 'New, not confirmed',
  'CONFIRMED': 'Confirmed',
  'ACCEPTED': 'Accepted by the kitchen',
  'PREPARING': 'Being prepared',
  'READY': 'Ready',
  'OUT_FOR_DELIVERY': 'Out for delivery',
  'DELIVERED': 'Delivered',
  'COMPLETED': 'Completed',
  'CANCELLED': 'Cancelled',
  'REJECTED': 'Rejected',
  'REFUNDED': 'Refunded',
};
const moveWords = {'CONFIRMED': 'Confirm', 'ACCEPTED': 'Accept', 'PREPARING': 'Start cooking', 'READY': 'Mark ready', 'COMPLETED': 'Complete', 'CANCELLED': 'Cancel', 'REJECTED': 'Reject'};

/// A random name for one action, so that sending it again cannot do it twice.
String newKey() {
  final random = Random.secure();
  return List.generate(32, (_) => random.nextInt(16).toRadixString(16)).join();
}

/// A delivery as the rider and the dispatcher see it. Money is paise.
class Delivery {
  Delivery.from(Json j)
    : orderId = j['orderId']! as String,
      number = j['number']! as String,
      status = j['status']! as String,
      zone = j['zone'] as String?,
      customerName = j['customerName'] as String? ?? '',
      phone = j['phone'] as String? ?? '',
      address = (j['address'] as Json?) ?? const {},
      landmark = j['landmark'] as String?,
      notes = j['notes'] as String?,
      items = [for (final i in (j['items'] as List<Object?>? ?? const []).cast<Json>()) '${i['quantity']} × ${i['name']}'],
      total = j['total']! as int,
      cashToCollect = j['cashToCollect']! as int,
      version = j['version']! as int,
      next = (j['allowedNext'] as List<Object?>? ?? const []).cast<String>(),
      promisedAt = j['promisedAt'] == null ? null : DateTime.parse(j['promisedAt']! as String);
  final String orderId, number, status, customerName, phone;
  final String? zone, landmark, notes;
  final Json address;
  final List<String> items;
  final int total, cashToCollect, version;
  final List<String> next;
  final DateTime? promisedAt;

  String get street => [address['line1'], address['line2']].whereType<String>().join(', ');
  String get town => '${address['city'] ?? ''} ${address['pinCode'] ?? ''}'.trim();
  static List<Delivery> all(Object? json) => _list(json, Delivery.from);
}

/// One ingredient's stock at a branch. Quantities are in the base unit: grams, millilitres or pieces.
class StockRow {
  StockRow.from(Json j)
    : ingredientId = j['ingredientId']! as String,
      name = j['name']! as String,
      unit = j['unit']! as String,
      quantity = (j['quantity']! as num).toDouble(),
      reorderLevel = (j['reorderLevel'] as num?)?.toDouble(),
      value = j['value']! as int,
      low = j['low'] == true;
  final String ingredientId, name, unit;
  final double quantity;
  final double? reorderLevel;
  final int value;
  final bool low;
  static List<StockRow> all(Object? json) => _list(json, StockRow.from);
}

/// How much there is, the way a cook would say it: 1.25 kg rather than 1250 g.
String amount(double quantity, String base) {
  String n(double x) => x == x.roundToDouble() ? x.toStringAsFixed(0) : x.toStringAsFixed(3).replaceFirst(RegExp(r'0+$'), '');
  if (base != 'pc' && quantity.abs() >= 1000) return '${n(quantity / 1000)} ${base == 'g' ? 'kg' : 'l'}';
  return '${n(quantity)} ${base == 'pc' ? (quantity.abs() == 1 ? 'piece' : 'pieces') : base}';
}

const unitsFor = {
  'g': [('g', 'g'), ('kg', 'kg')],
  'ml': [('ml', 'ml'), ('l', 'litres')],
  'pc': [('pc', 'pieces'), ('dozen', 'dozen')],
};
