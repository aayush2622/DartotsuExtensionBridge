import '../Models/DEpisode.dart';
import '../Models/DMedia.dart';
import '../Models/Page.dart';
import '../Models/Pages.dart';
import '../Models/Source.dart';
import '../Models/SourceFilter.dart';
import '../Models/SourcePreference.dart';
import '../Models/Video.dart';

abstract class SourceMethods {
  Source get source;

  Future<Pages> getPopular(int page);

  Future<Pages> getLatestUpdates(int page);

  /// The source's native filter/search-options list, with its default
  /// state. Empty for a source with no native filters.
  Future<List<SourceFilter>> getFilterList() async => [];

  /// [filters] is `[]`, or a list of [SourceFilter.toJson] maps built from
  /// what [getFilterList] returned, with the state fields the UI edited.
  Future<Pages> search(String query, int page, List<dynamic> filters);

  /// Canonical external tracker IDs supported by this source, in preference order.
  Future<List<String>> getSupportedTrackers() async => const [];

  /// Looks up entries matching [externalId] on [tracker] (1-indexed [page]).
  Future<Pages> searchByTracker(
    String tracker,
    String externalId, {
    int page = 1,
  }) async => Pages(list: [], hasNextPage: false);

  Future<DMedia> getDetail(DMedia media);

  Future<List<PageUrl>> getPageList(DEpisode episode);

  Future<List<Video>> getVideoList(DEpisode episode);

  Stream<List<Video>> getVideoStream(DEpisode episode) async* {
    yield await getVideoList(episode);
  }

  Future<String?> getNovelContent(DEpisode episode);

  Future<List<SourcePreference>> getPreference();

  Future<bool> setPreference(SourcePreference pref, dynamic value);

  Future<bool> openNativeSettings() async => false;
}

List<PageUrl> pagesWithHeaders(
  List<PageUrl> pages, {
  String? baseUrl,
  Map<String, String> headers = const {},
}) {
  final origin = _originOf(baseUrl);
  if (origin == null && headers.isEmpty) return pages;
  return [
    for (final page in pages)
      PageUrl(
        page.url,
        headers: _merged(origin, headers, page.headers),
        process: page.process,
      ),
  ];
}

Map<String, String>? _merged(
  String? origin,
  Map<String, String> shared,
  Map<String, String>? own,
) {
  final out = {...shared, ...?own};
  if (origin != null && !out.keys.any((k) => k.toLowerCase() == 'referer')) {
    out['Referer'] = origin;
  }
  return out.isEmpty ? null : out;
}

String? _originOf(String? baseUrl) {
  if (baseUrl == null || baseUrl.isEmpty) return null;
  final uri = Uri.tryParse(baseUrl);
  if (uri == null || !uri.hasScheme || uri.host.isEmpty) return null;
  return '${uri.scheme}://${uri.host}${uri.hasPort ? ':${uri.port}' : ''}/';
}
