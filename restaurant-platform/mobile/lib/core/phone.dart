/// Accepts 98765 43210, 098765 43210 or +91 98765 43210 and gives +919876543210, or null.
String? indianMobile(String typed) {
  final digits = typed.replaceAll(RegExp(r'[\s-]'), '').replaceFirst(RegExp(r'^(\+91|91(?=\d{10}$)|0)'), '');
  return RegExp(r'^[6-9]\d{9}$').hasMatch(digits) ? '+91$digits' : null;
}
