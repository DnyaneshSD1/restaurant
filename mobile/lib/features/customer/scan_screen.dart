import 'package:material_ui/material_ui.dart';
import 'package:mobile_scanner/mobile_scanner.dart';

import 'links.dart';

/// The camera, until it sees a table code or restaurant link. Pops with where it leads.
class ScanScreen extends StatefulWidget {
  const ScanScreen({super.key});

  @override
  State<ScanScreen> createState() => _ScanScreenState();
}

class _ScanScreenState extends State<ScanScreen> {
  final _camera = MobileScannerController(formats: const [BarcodeFormat.qrCode]);
  bool _done = false;
  String? _problem;

  @override
  void dispose() {
    _camera.dispose();
    super.dispose();
  }

  void _seen(BarcodeCapture capture) {
    if (_done) return;
    for (final code in capture.barcodes) {
      final where = Destination.read(code.rawValue ?? '');
      if (where != null) {
        _done = true;
        Navigator.of(context).pop(where);
        return;
      }
    }
    setState(() => _problem = 'That code is not a restaurant table code.');
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('Scan the table code')),
    body: Stack(
      children: [
        MobileScanner(
          controller: _camera,
          onDetect: _seen,
          errorBuilder: (context, error) => Center(
            child: Padding(
              padding: const EdgeInsets.all(24),
              child: Text(
                error.errorCode == MobileScannerErrorCode.permissionDenied
                    ? 'The app needs the camera to read the code. Allow it in Settings, or type the code instead.'
                    : 'The camera could not start. Type the code instead.',
                textAlign: TextAlign.center,
              ),
            ),
          ),
        ),
        if (_problem != null)
          Align(
            alignment: Alignment.bottomCenter,
            child: Container(
              margin: const EdgeInsets.all(24),
              padding: const EdgeInsets.all(16),
              color: Theme.of(context).colorScheme.surface,
              child: Semantics(liveRegion: true, child: Text(_problem!)),
            ),
          ),
      ],
    ),
  );
}
