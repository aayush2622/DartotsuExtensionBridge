import '../Models/DEpisode.dart';

final _namedEpisode = RegExp(
  r'(?:\bs\d+\s*e|\bepisode\s*|\bep\.?\s*|\be)(\d+(?:\.\d+)?)\b',
  caseSensitive: false,
);

/// Takes the numbers from the names when a source gives every episode the same
/// one. A negative number means the source has none, so those are counted from
/// the oldest when the names don't say either.
void _unstackNumbers(List<DEpisode> input) {
  if (input.isEmpty) return;
  final first = input.first.episodeNumber;
  if (input.any((e) => e.episodeNumber != first)) return;
  final unknown = (double.tryParse(first) ?? 0) < 0;
  if (!unknown && input.length < 3) return;
  final named = [
    for (final e in input) _namedEpisode.firstMatch(e.name ?? '')?.group(1),
  ];
  final usable =
      !named.contains(null) &&
      {for (final n in named) double.parse(n!)}.length == input.length;
  if (!usable && !unknown) return;
  for (final (i, e) in input.indexed) {
    e.episodeNumber = usable ? named[i]! : '${input.length - i}';
  }
}

List<DEpisode> normalizeEpisodes(List<DEpisode> input) {
  _unstackNumbers(input);
  var first = true;
  var normalize = false;
  var shift = 0;
  final seen = <String, int>{};
  final ordered = input.reversed.toList();
  final out = <DEpisode>[];
  for (final (index, ep) in ordered.indexed) {
    final number = double.tryParse(ep.episodeNumber) ?? (index + 1).toDouble();
    if (first) {
      first = false;
      if (number > 3.0) normalize = true;
    }
    var label = ep.episodeNumber;
    if (normalize) {
      if (number % 1 != 0) {
        shift--;
        final remainder = double.parse((number % 1).toStringAsFixed(2));
        label = (index + 1 + remainder + shift).toString();
      } else {
        label = (index + 1 + shift).toString();
      }
    }
    final count = seen[label];
    if (count != null) {
      seen[label] = count + 1;
      label = '$label.${count + 1}';
    } else {
      seen[label] = 1;
    }
    ep.episodeNumber = label;
    out.add(ep);
  }
  out.sort(
    (a, b) => (double.tryParse(a.episodeNumber) ?? 0).compareTo(
      double.tryParse(b.episodeNumber) ?? 0,
    ),
  );
  return out;
}

final _chapterNumber = RegExp(r'([0-9]+)(\.[0-9]+)?');
final _volume = RegExp(r'\b(?:v|ver|vol|version|volume|season|s)[^a-z]?[0-9]+');

double? parseChapterNumber(String title, String name) {
  var text = name.toLowerCase().replaceAll(title.toLowerCase(), '').trim();
  text = text.replaceAll(',', '.').replaceAll('-', '.').replaceAll(_volume, '');
  final match = _chapterNumber.firstMatch(text);
  if (match == null) return null;
  return double.tryParse('${match.group(1)}${match.group(2) ?? ''}');
}

final _extraChapter = RegExp(
  r'\b(ex|extra|illustration|bonus|omake|notice|announcement|afterword|hiatus)\b',
  caseSensitive: false,
);

List<DEpisode> prepareChapters(List<DEpisode> input, String title) {
  final out = <DEpisode>[];
  double? previous;
  for (final (index, ch) in input.reversed.indexed) {
    final known = double.tryParse(ch.episodeNumber);
    final found =
        (known != null && known > 0 ? known : null) ??
        parseChapterNumber(title, ch.name ?? '');
    // Extras sit just after the chapter before them, so they are not counted.
    final extra =
        found == null &&
        previous != null &&
        _extraChapter.hasMatch(ch.name ?? '');
    final value =
        found ??
        (extra
            ? double.parse((previous + 0.1).toStringAsFixed(2))
            : (index + 1).toDouble());
    previous = value;
    ch.episodeNumber = value == value.truncateToDouble()
        ? value.toInt().toString()
        : value.toString();
    out.add(ch);
  }
  return out;
}

List<DEpisode> normalizeIsolate(List<DEpisode> input) => normalizeAll(input);

final _digits = RegExp(r'\d+');

int _naturalCompare(String a, String b) {
  final x = int.tryParse(_digits.firstMatch(a)?.group(0) ?? '');
  final y = int.tryParse(_digits.firstMatch(b)?.group(0) ?? '');
  if (x != null && y != null && x != y) return x.compareTo(y);
  return a.toLowerCase().compareTo(b.toLowerCase());
}

Map<String, List<DEpisode>>? _seasonGroups(
  List<DEpisode> input,
  double Function(DEpisode e, int index) numberOf,
) {
  final groups = <String, List<DEpisode>>{};
  for (final e in input) {
    final name = e.scanlator?.trim() ?? '';
    if (name.isEmpty) return null;
    (groups[name] ??= []).add(e);
  }
  if (groups.length < 2) return null;
  final seen = <double>{};
  var overlap = false;
  for (final group in groups.values) {
    final numbers = {
      for (final (i, e) in group.reversed.indexed) numberOf(e, i),
    };
    if (numbers.any(seen.contains)) overlap = true;
    seen.addAll(numbers);
  }
  return overlap ? groups : null;
}

String? seasonOf(DEpisode e) => e.scanlator?.trim();

final _seasonEpisode = RegExp(
  r'\bs(?:eason)?\s*(\d+)\s*[:\-.,]?\s*e(?:p(?:isode)?)?\.?\s*\d+',
  caseSensitive: false,
);

/// Some sources number every season from one and only say which in the name.
void _seasonsFromNames(List<DEpisode> input) {
  if (input.length < 2) return;
  final group = input.first.scanlator;
  if (input.any((e) => e.scanlator != group)) return;
  if ({for (final e in input) e.episodeNumber}.length == input.length) return;
  final found = [
    for (final e in input) _seasonEpisode.firstMatch(e.name ?? '')?.group(1),
  ];
  if (found.contains(null)) return;
  if ({for (final s in found) int.parse(s!)}.length < 2) return;
  for (final (i, e) in input.indexed) {
    e.scanlator = 'Season ${int.parse(found[i]!)}';
  }
}

List<DEpisode> normalizeAll(List<DEpisode> input) {
  _seasonsFromNames(input);
  final groups = _seasonGroups(
    input,
    (e, i) => double.tryParse(e.episodeNumber) ?? (i + 1).toDouble(),
  );
  if (groups == null) return normalizeEpisodes(input);
  final names = groups.keys.toList()..sort(_naturalCompare);
  return [for (final name in names) ...normalizeEpisodes(groups[name]!)];
}

Map<String, double> seasonOffsets(
  List<DEpisode> normalized,
  List<String> order,
) {
  final counts = <String, Set<double>>{};
  for (final e in normalized) {
    final name = seasonOf(e);
    final number = double.tryParse(e.episodeNumber);
    if (name == null || number == null) continue;
    (counts[name] ??= {}).add(number);
  }
  final out = <String, double>{};
  var total = 0.0;
  for (final name in order) {
    out[name] = total;
    total += counts[name]?.length ?? 0;
  }
  return out;
}

List<String> seasonNames(List<DEpisode> normalized) =>
    _seasonGroups(
      normalized,
      (e, i) => double.tryParse(e.episodeNumber) ?? (i + 1).toDouble(),
    )?.keys.toList() ??
    const [];

DateTime? parseUploadDate(String? raw) {
  if (raw == null || raw.isEmpty) return null;
  final millis = int.tryParse(raw);
  if (millis != null && millis > 100000000) {
    return DateTime.fromMillisecondsSinceEpoch(
      millis < 100000000000 ? millis * 1000 : millis,
    );
  }
  return DateTime.tryParse(raw);
}
