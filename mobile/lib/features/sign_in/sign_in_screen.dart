import 'dart:async';

import 'package:flutter/services.dart';
import 'package:material_ui/material_ui.dart';

import '../../core/phone.dart';
import '../../core/session/session.dart';
import 'form_kit.dart';

/// Customers use a code. Staff use their password, or a code if they forgot it.
class SignInScreen extends StatefulWidget {
  const SignInScreen({super.key, required this.session});

  final Session session;

  @override
  State<SignInScreen> createState() => _SignInScreenState();
}

class _SignInScreenState extends State<SignInScreen> with Submitting {
  final _phone = TextEditingController();
  final _password = TextEditingController();
  late bool _usePassword = widget.session.app == AppKind.staff;
  String? _sentTo;
  int _wait = 30;

  @override
  void dispose() {
    _phone.dispose();
    _password.dispose();
    super.dispose();
  }

  Future<void> _go() async {
    final phone = indianMobile(_phone.text);
    if (phone == null || (_usePassword && _password.text.isEmpty)) {
      setState(() => fieldProblems = {
            if (phone == null) 'phone': 'Enter a 10-digit mobile number',
            if (_usePassword && _password.text.isEmpty) 'password': 'Enter your password',
          });
      return;
    }
    await submit(() async {
      if (_usePassword) return widget.session.signInStaff(phone, _password.text);
      final wait = await widget.session.sendCode(phone);
      if (mounted) {
        setState(() {
          _wait = wait;
          _sentTo = phone;
        });
      }
    });
  }

  @override
  Widget build(BuildContext context) {
    final staff = widget.session.app == AppKind.staff;
    if (_sentTo case final String phone) return CodeScreen(session: widget.session, phone: phone, wait: _wait, onBack: () => setState(() => _sentTo = null));
    return SignInPage(title: staff ? 'Staff sign-in' : 'Sign in to order', children: [
      problemBox,
      AutofillGroup(
        child: Column(spacing: 16, children: [
          TextField(
            controller: _phone,
            keyboardType: TextInputType.phone,
            autofillHints: const [AutofillHints.telephoneNumberNational],
            textInputAction: _usePassword ? TextInputAction.next : TextInputAction.done,
            onSubmitted: _usePassword ? null : (_) => _go(),
            decoration: InputDecoration(labelText: 'Mobile number', errorText: fieldProblems['phone'], border: const OutlineInputBorder()),
          ),
          if (_usePassword)
            TextField(
              controller: _password,
              obscureText: true,
              autofillHints: const [AutofillHints.password],
              onSubmitted: (_) => _go(),
              decoration: InputDecoration(labelText: 'Password', errorText: fieldProblems['password'], border: const OutlineInputBorder()),
            ),
        ]),
      ),
      submitButton(_usePassword ? 'Sign in' : 'Send code', _go),
      if (staff)
        TextButton(
          onPressed: busy ? null : () => setState(() => _usePassword = !_usePassword),
          child: Text(_usePassword ? 'Use a code instead' : 'Use my password'),
        ),
    ]);
  }
}

class CodeScreen extends StatefulWidget {
  const CodeScreen({super.key, required this.session, required this.phone, required this.wait, required this.onBack});

  final Session session;
  final String phone;
  final int wait;
  final VoidCallback onBack;

  @override
  State<CodeScreen> createState() => _CodeScreenState();
}

class _CodeScreenState extends State<CodeScreen> with Submitting {
  final _code = TextEditingController();
  Timer? _timer;
  late int _left;

  @override
  void initState() {
    super.initState();
    _count(widget.wait);
  }

  void _count(int seconds) {
    _left = seconds;
    _timer?.cancel();
    _timer = Timer.periodic(const Duration(seconds: 1), (timer) {
      setState(() => _left--);
      if (_left <= 0) timer.cancel();
    });
  }

  @override
  void dispose() {
    _timer?.cancel();
    _code.dispose();
    super.dispose();
  }

  Future<void> _go() async {
    if (_code.text.length != 6) return setState(() => fieldProblems = const {'code': 'Enter the 6-digit code'});
    await submit(() => widget.session.verifyCode(widget.phone, _code.text));
  }

  @override
  Widget build(BuildContext context) => SignInPage(title: 'Enter the code', onBack: widget.onBack, children: [
        Text('Sent to ${widget.phone}'),
        problemBox,
        TextField(
          controller: _code,
          autofocus: true,
          keyboardType: TextInputType.number,
          maxLength: 6,
          autofillHints: const [AutofillHints.oneTimeCode],
          inputFormatters: [FilteringTextInputFormatter.digitsOnly],
          onChanged: (text) {
            if (text.length == 6) unawaited(_go());
          },
          decoration: InputDecoration(labelText: 'Code', errorText: fieldProblems['code'], border: const OutlineInputBorder()),
        ),
        submitButton('Continue', _go),
        TextButton(
          onPressed: _left > 0 || busy ? null : () => submit(() async => _count(await widget.session.sendCode(widget.phone))),
          child: Text(_left > 0 ? 'Send again in ${_left}s' : 'Send again'),
        ),
      ]);
}

class SecondStepScreen extends StatefulWidget {
  const SecondStepScreen({super.key, required this.session, required this.challengeId});

  final Session session;
  final String challengeId;

  @override
  State<SecondStepScreen> createState() => _SecondStepScreenState();
}

class _SecondStepScreenState extends State<SecondStepScreen> with Submitting {
  final _code = TextEditingController();

  @override
  void dispose() {
    _code.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => SignInPage(title: 'Two-step sign-in', onBack: widget.session.signOut, children: [
        const Text('Enter the code from your authenticator app, or a recovery code.'),
        problemBox,
        TextField(
          controller: _code,
          autofocus: true,
          autocorrect: false,
          decoration: InputDecoration(labelText: 'Code', errorText: fieldProblems['code'], border: const OutlineInputBorder()),
        ),
        submitButton('Continue', () => submit(() => widget.session.secondStep(widget.challengeId, _code.text.trim()))),
      ]);
}

class ChooseScreen extends StatefulWidget {
  const ChooseScreen({super.key, required this.session, required this.places});

  final Session session;
  final List<Experience> places;

  @override
  State<ChooseScreen> createState() => _ChooseScreenState();
}

class _ChooseScreenState extends State<ChooseScreen> with Submitting {
  @override
  Widget build(BuildContext context) => SignInPage(title: 'Where are you working today?', onBack: widget.session.signOut, children: [
        problemBox,
        for (final place in widget.places)
          Card(
            margin: EdgeInsets.zero,
            clipBehavior: Clip.antiAlias,
            child: ListTile(
              enabled: !busy,
              title: Text(place.restaurantName ?? ''),
              subtitle: Text(place.role ?? ''),
              onTap: () => submit(() => widget.session.choose(place)),
            ),
          ),
      ]);
}
