/// Where a scanned code, a pasted link or an opened link leads.
sealed class Destination {
  const Destination();

  /// Reads a table code's link (…/q/{id}), a restaurant's link (…/restaurant/{slug} or …/r/{slug}), or a bare code.
  static Destination? read(String text) {
    final t = text.trim();
    if (t.isEmpty) return null;
    final uri = Uri.tryParse(t);
    final parts = uri != null && uri.hasScheme ? uri.pathSegments.where((s) => s.isNotEmpty).toList() : <String>[];
    if (parts.length >= 2) {
      final id = parts[1];
      return switch (parts[0]) {
        'q' when _code.hasMatch(id) => TableCode(id),
        'r' || 'restaurant' when _slug.hasMatch(id) => RestaurantLink(id),
        _ => null,
      };
    }
    if (uri != null && uri.hasScheme) return null;
    // Typed by hand from the sticker: the code alone.
    return _code.hasMatch(t) ? TableCode(t) : null;
  }

  static final _code = RegExp(r'^[\w-]{1,64}$');
  static final _slug = RegExp(r'^[a-z0-9]+(-[a-z0-9]+)*$');
}

class TableCode extends Destination {
  const TableCode(this.publicId);
  final String publicId;
  @override
  bool operator ==(Object other) => other is TableCode && other.publicId == publicId;
  @override
  int get hashCode => publicId.hashCode;
}

class RestaurantLink extends Destination {
  const RestaurantLink(this.slug);
  final String slug;
  @override
  bool operator ==(Object other) => other is RestaurantLink && other.slug == slug;
  @override
  int get hashCode => slug.hashCode;
}
