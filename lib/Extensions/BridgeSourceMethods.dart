import 'dart:convert';

import 'package:flutter/foundation.dart';

import '../../Extensions/SourceMethods.dart';
import '../../Models/DEpisode.dart';
import '../../Models/DMedia.dart';
import '../../Models/Page.dart';
import '../../Models/Pages.dart';
import '../../Models/Source.dart';
import '../../Network/PageProxy.dart';
import '../../Models/SourceFilter.dart';
import '../../Models/SourcePreference.dart';
import '../../Models/Video.dart';
import 'ExtensionBridge.dart';

abstract class BridgeSourceMethods<T extends Source> extends SourceMethods {
  @override
  final T source;

  final ExtensionBridge bridge;

  BridgeSourceMethods(this.source, this.bridge);

  bool get isAnime => source.itemType == ItemType.anime;

  Map<String, dynamic> _mediaToJson(DMedia media) => {
    'title': media.title,
    'url': media.url,
    'thumbnail_url': media.cover,
    'description': media.description,
    'author': media.author,
    'artist': media.artist,
    'genre': media.genre,
  };

  Map<String, dynamic> _episodeToJson(DEpisode episode) => {
    'name': episode.name,
    'url': episode.url,
    'date_upload': episode.dateUpload,
    'description': episode.description,
    'episode_number': episode.episodeNumber,
    'scanlator': episode.scanlator,
    'thumbnail': episode.thumbnail,
  };

  @override
  Future<DMedia> getDetail(DMedia media) async {
    final result = await bridge.call<Map<String, dynamic>>('getDetail', {
      'sourceId': source.id,
      'isAnime': isAnime,
      'media': jsonEncode(_mediaToJson(media)),
    });

    return compute(DMedia.fromJson, result);
  }

  @override
  Future<Pages> getPopular(int page) async {
    final result = await bridge.call<Map<String, dynamic>>('getPopular', {
      'sourceId': source.id,
      'isAnime': isAnime,
      'page': page,
    });

    return compute(Pages.fromJson, result);
  }

  @override
  Future<Pages> getLatestUpdates(int page) async {
    final result = await bridge.call<Map<String, dynamic>>('getLatestUpdates', {
      'sourceId': source.id,
      'isAnime': isAnime,
      'page': page,
    });

    return compute(Pages.fromJson, result);
  }

  @override
  Future<List<SourceFilter>> getFilterList() async {
    final result = await bridge.call<List<dynamic>?>('getFilterList', {
      'sourceId': source.id,
      'isAnime': isAnime,
    });
    return (result ?? const [])
        .map((e) => SourceFilter.fromJson(Map<String, dynamic>.from(e)))
        .toList();
  }

  @override
  Future<Pages> search(String query, int page, List filters) async {
    final result = await bridge.call<Map<String, dynamic>>('search', {
      'sourceId': source.id,
      'isAnime': isAnime,
      'query': query,
      'page': page,
      'filters': jsonEncode(filters),
    });

    return compute(Pages.fromJson, result);
  }

  @override
  Future<List<String>> getSupportedTrackers() async {
    final result = await bridge.call<List<dynamic>?>('getSupportedTrackers', {
      'sourceId': source.id,
      'isAnime': isAnime,
    });
    return (result ?? const []).map((e) => e.toString()).toList();
  }

  @override
  Future<Pages> searchByTracker(
    String tracker,
    String externalId, {
    int page = 1,
  }) async {
    final result = await bridge.call<Map<String, dynamic>>('searchByTracker', {
      'sourceId': source.id,
      'isAnime': isAnime,
      'tracker': tracker,
      'externalId': externalId,
      'page': page,
    });

    return compute(Pages.fromJson, result);
  }

  @override
  Future<List<Video>> getVideoList(DEpisode episode) async {
    final result = await bridge.call<List<dynamic>>('getVideoList', {
      'sourceId': source.id,
      'isAnime': isAnime,
      'episode': jsonEncode(_episodeToJson(episode)),
    });

    return compute(parseVideos, result);
  }

  @override
  Stream<List<Video>> getVideoStream(DEpisode episode) async* {
    final args = {
      'sourceId': source.id,
      'isAnime': isAnime,
      'episode': jsonEncode(_episodeToJson(episode)),
    };
    await for (final raw in bridge.stream('getVideoList', args)) {
      if (raw is! List) continue;
      yield await compute(parseVideos, List<dynamic>.from(raw));
    }
  }

  @override
  Future<List<PageUrl>> getPageList(DEpisode episode) async {
    final result = await bridge.call<List<dynamic>>('getPageList', {
      'sourceId': source.id,
      'isAnime': isAnime,
      'episode': jsonEncode(_episodeToJson(episode)),
    });

    final pages = await compute(parsePageUrls, result);
    final withHeaders = pagesWithHeaders(pages, baseUrl: source.baseUrl);
    await _serveFetched(withHeaders, result);
    return withHeaders;
  }

  Future<void> _serveFetched(List<PageUrl> pages, List<dynamic> raw) async {
    final wanted = [
      for (final e in raw)
        if (e is Map && e['url'] != null) e,
    ];
    if (wanted.length != pages.length) return;
    for (final (i, entry) in wanted.indexed) {
      final fetch = entry['fetch'];
      if (fetch == null) continue;
      final payload = jsonEncode(fetch);
      pages[i]
        ..url = await PageProxy.serve(() async {
          final result = await bridge.call<Map<dynamic, dynamic>>(
            'getPageImage',
            {'sourceId': source.id, 'isAnime': isAnime, 'page': payload},
          );
          return base64Decode(result['data'] as String);
        })
        ..headers = null;
    }
  }

  @override
  Future<List<SourcePreference>> getPreference() async {
    // A backend with no settings may answer with an empty payload.
    final result = await bridge.call<List<dynamic>?>('getPreference', {
      'sourceId': source.id,
      'isAnime': isAnime,
    });

    return (result ?? const [])
        .map((e) => mapToSourcePreference(Map<String, dynamic>.from(e)))
        .toList();
  }

  @override
  Future<bool> setPreference(SourcePreference pref, dynamic value) {
    return bridge.call<bool>('saveSourcePreference', {
      'sourceId': source.id,
      'key': pref.key,
      'value': jsonEncode({'value': value}),
    });
  }

  @override
  Future<String?> getNovelContent(DEpisode episode) async {
    final pages = await bridge.call<List<dynamic>>('getNovelContent', {
      'sourceId': source.id,
      'episode': jsonEncode(_episodeToJson(episode)),
    });
    return pages.join('\n');
  }

  static List<Video> parseVideos(List<dynamic> list) {
    final videos = <Video>[];
    for (final e in list) {
      if (e == null) continue;
      try {
        videos.add(Video.fromJson(Map<String, dynamic>.from(e)));
      } catch (err) {
        // Runs inside compute() - debugPrint, not Logger.log (see
        // CLAUDE.md). One malformed entry from the JVM bridge must not
        // take down the whole video list.
        debugPrint('Skipping malformed video entry: $err');
      }
    }
    return videos;
  }

  static List<PageUrl> parsePageUrls(List<dynamic> list) {
    final pages = <PageUrl>[];
    for (final e in list) {
      if (e == null) continue;
      try {
        pages.add(PageUrl.fromJson(Map<String, dynamic>.from(e)));
      } catch (err) {
        debugPrint('Skipping malformed page entry: $err');
      }
    }
    return pages;
  }
}

SourcePreference mapToSourcePreference(Map<String, dynamic> json) {
  final type = json['type'] as String?;
  switch (type) {
    case 'checkbox':
      return SourcePreference(
        key: json['key'],
        type: type,
        checkBoxPreference: CheckBoxPreference(
          title: json['title'],
          summary: json['summary'],
          value: json['value'],
        ),
      );

    case 'switch':
      return SourcePreference(
        key: json['key'],
        type: type,
        switchPreferenceCompat: SwitchPreferenceCompat(
          title: json['title'],
          summary: json['summary'],
          value: json['value'],
        ),
      );

    case 'list':
      final entries = (json['entries'] as List?)
          ?.map((e) => e.toString())
          .toList();
      final entryValues = (json['entryValues'] as List?)
          ?.map((e) => e.toString())
          .toList();
      final valueIndex = entryValues?.indexOf(json['value']?.toString() ?? '');
      return SourcePreference(
        key: json['key'],
        type: type,
        listPreference: ListPreference(
          title: json['title'],
          summary: json['summary'],
          value: json['value']?.toString(),
          entries: entries,
          entryValues: entryValues,
          valueIndex: valueIndex != -1 ? valueIndex : 0,
        ),
      );

    case 'multi_select':
      final entries = (json['entries'] as List?)
          ?.map((e) => e.toString())
          .toList();
      final entryValues = (json['entryValues'] as List?)
          ?.map((e) => e.toString())
          .toList();
      final values =
          (json['value'] as List?)?.map((e) => e.toString()).toList() ?? [];
      return SourcePreference(
        key: json['key'],
        type: type,
        multiSelectListPreference: MultiSelectListPreference(
          title: json['title'],
          summary: json['summary'],
          entries: entries,
          entryValues: entryValues,
          values: values,
        ),
      );

    case 'text':
      return SourcePreference(
        key: json['key'],
        type: type,
        editTextPreference: EditTextPreference(
          title: json['title'],
          summary: json['summary'],
          value: json['value']?.toString(),
        ),
      );

    default:
      return SourcePreference(key: json['key']);
  }
}
