/// Whole paise in, as the API sends it: 12500050 gives ₹1,25,000.50.
String formatMoney(int paise) {
  final whole = (paise ~/ 100).toString();
  final last = whole.length > 3 ? whole.substring(whole.length - 3) : whole;
  final head = whole.length > 3 ? '${whole.substring(0, whole.length - 3).replaceAllMapped(RegExp(r'(\d)(?=(\d\d)+$)'), (m) => '${m[1]},')},' : '';
  return '₹$head$last.${(paise % 100).toString().padLeft(2, '0')}';
}
