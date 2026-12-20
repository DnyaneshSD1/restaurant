import 'package:flutter_test/flutter_test.dart';
import 'package:platform_mobile/core/phone.dart';

void main() {
  for (final typed in ['9876543210', '98765 43210', '09876543210', '+91 98765-43210', '919876543210']) {
    test('"$typed" is a mobile number', () => expect(indianMobile(typed), '+919876543210'));
  }
  for (final typed in ['', '12345', '5876543210', '+1 415 555 0100', '98765432101']) {
    test('"$typed" is not', () => expect(indianMobile(typed), isNull));
  }
}
