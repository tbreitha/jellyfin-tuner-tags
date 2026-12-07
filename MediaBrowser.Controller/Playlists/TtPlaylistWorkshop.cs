using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using Jellyfin.Data.Enums;
using Jellyfin.Database.Implementations.Entities;
using Jellyfin.Database.Implementations.Enums;
using MediaBrowser.Common.Configuration;
using MediaBrowser.Common.Extensions;
using MediaBrowser.Controller.Entities;
using MediaBrowser.Controller.Entities.Audio;
using MediaBrowser.Controller.Library;
using MediaBrowser.Model.Entities;
using MediaBrowser.Model.Playlists;
using Microsoft.Extensions.Logging;

namespace MediaBrowser.Controller.Playlists;

/// <summary>
/// Tuner-Tags: "Playlist-Werkstatt" – build music playlists quickly (search, whole albums/artists, sorting, import)
/// and automatic playlists filled by rules (artists, albums, genres, years, favorites, sorting).
/// Everything runs with the rights of the calling user; the rules of automatic playlists are kept in
/// <c>data/tt-playlist-rules.json</c> and refreshed by the scheduled task "Automatische Playlists".
/// Based on the add-on by Chello (MIT).
/// </summary>
public partial class TtPlaylistWorkshop
{
    private const string RulesFileName = "tt-playlist-rules.json";
    private const int SaveChunk = 500;
    private static readonly Lock _rulesLock = new();
    private static readonly SemaphoreSlim _refreshLock = new(1, 1);
    private static string? _lastRun;
    private static string _lastMessage = string.Empty;

    private static readonly Dictionary<string, (ItemSortBy[] SortBy, SortOrder Order)> _sortings = new(StringComparer.Ordinal)
    {
        ["zufall"] = ([ItemSortBy.Random], SortOrder.Ascending),
        ["meistgehoert"] = ([ItemSortBy.PlayCount], SortOrder.Descending),
        ["neu"] = ([ItemSortBy.DateCreated], SortOrder.Descending),
        ["zuletzt"] = ([ItemSortBy.DatePlayed], SortOrder.Descending),
        ["titel"] = ([ItemSortBy.Album, ItemSortBy.ParentIndexNumber, ItemSortBy.IndexNumber], SortOrder.Ascending),
        ["jahr"] = ([ItemSortBy.ProductionYear, ItemSortBy.Album, ItemSortBy.ParentIndexNumber, ItemSortBy.IndexNumber], SortOrder.Ascending),
    };

    private readonly ILibraryManager _libraryManager;
    private readonly IPlaylistManager _playlistManager;
    private readonly IUserManager _userManager;
    private readonly IUserDataManager _userDataManager;
    private readonly IApplicationPaths _appPaths;
    private readonly ILogger _logger;

    /// <summary>
    /// Initializes a new instance of the <see cref="TtPlaylistWorkshop"/> class.
    /// </summary>
    /// <param name="libraryManager">The library manager.</param>
    /// <param name="playlistManager">The playlist manager.</param>
    /// <param name="userManager">The user manager.</param>
    /// <param name="userDataManager">The user data manager.</param>
    /// <param name="appPaths">The application paths.</param>
    /// <param name="logger">The logger.</param>
    public TtPlaylistWorkshop(
        ILibraryManager libraryManager,
        IPlaylistManager playlistManager,
        IUserManager userManager,
        IUserDataManager userDataManager,
        IApplicationPaths appPaths,
        ILogger logger)
    {
        _libraryManager = libraryManager;
        _playlistManager = playlistManager;
        _userManager = userManager;
        _userDataManager = userDataManager;
        _appPaths = appPaths;
        _logger = logger;
    }

    private string RulesPath => Path.Combine(_appPaths.DataPath, RulesFileName);

    private static string N(Guid id) => id.ToString("N", CultureInfo.InvariantCulture);

    // ---------- libraries / queries ----------

    /// <summary>
    /// Gets all music libraries the user can see.
    /// </summary>
    /// <param name="user">The user.</param>
    /// <returns>The libraries.</returns>
    public IReadOnlyList<BaseItem> MusicLibraries(User user)
        => _libraryManager.GetUserRootFolder().GetChildren(user, true)
            .OfType<CollectionFolder>()
            .Where(f => f.CollectionType == CollectionType.music)
            .Cast<BaseItem>()
            .ToList();

    /// <summary>
    /// Gets the music libraries as JSON (id, name).
    /// </summary>
    /// <param name="user">The user.</param>
    /// <returns>The libraries.</returns>
    public JsonArray Libraries(User user)
        => new(MusicLibraries(user).Select(l => (JsonNode)new JsonObject { ["id"] = N(l.Id), ["name"] = l.Name }).ToArray());

    /// <summary>Runs the same query in every (chosen) music library and merges the results without duplicates.</summary>
    private List<BaseItem> AcrossLibraries(User user, IReadOnlyCollection<Guid>? libraries, Action<InternalItemsQuery> setup)
    {
        var all = MusicLibraries(user).Select(l => l.Id).ToList();
        var chosen = libraries is { Count: > 0 } ? all.Where(libraries.Contains).ToList() : all;
        if (chosen.Count == 0)
        {
            chosen = all;
        }

        var result = new List<BaseItem>();
        var seen = new HashSet<Guid>();
        foreach (var library in chosen)
        {
            var query = new InternalItemsQuery(user) { ParentId = library, Recursive = true };
            setup(query);
            foreach (var item in _libraryManager.GetItemList(query))
            {
                if (seen.Add(item.Id))
                {
                    result.Add(item);
                }
            }
        }

        return result;
    }

    private List<BaseItem> ArtistsAcrossLibraries(User user, string text, int limit)
    {
        var result = new List<BaseItem>();
        var seen = new HashSet<Guid>();
        foreach (var library in MusicLibraries(user))
        {
            var query = new InternalItemsQuery(user)
            {
                AncestorIds = [library.Id],
                SearchTerm = text,
                Limit = limit,
                OrderBy = [(ItemSortBy.SortName, SortOrder.Ascending)]
            };
            foreach (var (item, _) in _libraryManager.GetArtists(query).Items)
            {
                if (seen.Add(item.Id))
                {
                    result.Add(item);
                }
            }
        }

        return result.Take(limit).ToList();
    }

    private static string ImageOf(BaseItem item) => item.HasImage(ImageType.Primary) ? N(item.Id) : string.Empty;

    /// <summary>Slim track data for the browser.</summary>
    private static JsonObject Track(BaseItem item)
    {
        var audio = item as Audio;
        var album = audio?.AlbumEntity;
        var artists = audio?.Artists is { Count: > 0 } a ? string.Join(", ", a) : (audio?.AlbumArtists.FirstOrDefault() ?? string.Empty);
        return new JsonObject
        {
            ["id"] = N(item.Id),
            ["name"] = item.Name ?? string.Empty,
            ["kuenstler"] = artists,
            ["album"] = item.Album ?? string.Empty,
            ["album_id"] = album is null ? string.Empty : N(album.Id),
            ["jahr"] = item.ProductionYear,
            ["dauer"] = (long)Math.Round((item.RunTimeTicks ?? 0) / 1e7),
            ["bild"] = album is not null && album.HasImage(ImageType.Primary) ? N(album.Id) : ImageOf(item)
        };
    }

    private static JsonArray Tracks(IEnumerable<BaseItem> items) => new(items.Select(i => (JsonNode)Track(i)).ToArray());

    // ---------- search ----------

    /// <summary>
    /// Search-as-you-type over artists, albums and tracks.
    /// </summary>
    /// <param name="user">The user.</param>
    /// <param name="text">The search text.</param>
    /// <returns>Artists, albums and tracks.</returns>
    public JsonObject Search(User user, string? text)
    {
        if (string.IsNullOrWhiteSpace(text))
        {
            return new JsonObject { ["kuenstler"] = new JsonArray(), ["alben"] = new JsonArray(), ["titel"] = new JsonArray() };
        }

        var artists = ArtistsAcrossLibraries(user, text, 12);
        var albums = AcrossLibraries(user, null, q =>
        {
            q.SearchTerm = text;
            q.IncludeItemTypes = [BaseItemKind.MusicAlbum];
            q.Limit = 16;
        }).Take(16).ToList();
        var tracks = AcrossLibraries(user, null, q =>
        {
            q.SearchTerm = text;
            q.IncludeItemTypes = [BaseItemKind.Audio];
            q.Limit = 60;
        }).Take(60).ToList();

        // Jellyfin finds albums only by their own name: add the albums of the artists found
        if (artists.Count > 0)
        {
            var seen = albums.Select(a => a.Id).ToHashSet();
            var ids = artists.Take(4).Select(a => a.Id).ToArray();
            foreach (var album in AcrossLibraries(user, null, q =>
            {
                q.ArtistIds = ids;
                q.IncludeItemTypes = [BaseItemKind.MusicAlbum];
                q.OrderBy = [(ItemSortBy.ProductionYear, SortOrder.Ascending), (ItemSortBy.SortName, SortOrder.Ascending)];
                q.Limit = 24;
            }))
            {
                if (albums.Count >= 24)
                {
                    break;
                }

                if (seen.Add(album.Id))
                {
                    albums.Add(album);
                }
            }
        }

        return new JsonObject
        {
            ["kuenstler"] = new JsonArray(artists.Select(a => (JsonNode)new JsonObject
            {
                ["id"] = N(a.Id),
                ["name"] = a.Name,
                ["bild"] = ImageOf(a)
            }).ToArray()),
            ["alben"] = new JsonArray(albums.Select(a => (JsonNode)new JsonObject
            {
                ["id"] = N(a.Id),
                ["name"] = a.Name,
                ["kuenstler"] = (a as MusicAlbum)?.AlbumArtists.FirstOrDefault() ?? string.Empty,
                ["jahr"] = a.ProductionYear,
                ["bild"] = ImageOf(a)
            }).ToArray()),
            ["titel"] = Tracks(tracks)
        };
    }

    /// <summary>
    /// Gets all tracks of an album or an artist.
    /// </summary>
    /// <param name="user">The user.</param>
    /// <param name="kind"><c>album</c> or <c>kuenstler</c>.</param>
    /// <param name="id">The album or artist id.</param>
    /// <returns>The tracks.</returns>
    public JsonArray TracksOf(User user, string? kind, Guid id)
    {
        if (string.Equals(kind, "album", StringComparison.Ordinal))
        {
            if (_libraryManager.GetItemById<BaseItem>(id, user) is null)
            {
                return new JsonArray();
            }

            return Tracks(_libraryManager.GetItemList(new InternalItemsQuery(user)
            {
                ParentId = id,
                Recursive = true,
                IncludeItemTypes = [BaseItemKind.Audio],
                OrderBy = [(ItemSortBy.ParentIndexNumber, SortOrder.Ascending), (ItemSortBy.IndexNumber, SortOrder.Ascending), (ItemSortBy.SortName, SortOrder.Ascending)]
            }));
        }

        return Tracks(AcrossLibraries(user, null, q =>
        {
            q.ArtistIds = [id];
            q.IncludeItemTypes = [BaseItemKind.Audio];
            q.OrderBy = [(ItemSortBy.ProductionYear, SortOrder.Ascending), (ItemSortBy.Album, SortOrder.Ascending), (ItemSortBy.ParentIndexNumber, SortOrder.Ascending), (ItemSortBy.IndexNumber, SortOrder.Ascending)];
        }));
    }

    /// <summary>
    /// Gets the music genres.
    /// </summary>
    /// <param name="user">The user.</param>
    /// <returns>The genre names.</returns>
    public JsonArray Genres(User user)
    {
        var names = new SortedSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var library in MusicLibraries(user))
        {
            var query = new InternalItemsQuery(user) { AncestorIds = [library.Id] };
            foreach (var (item, _) in _libraryManager.GetMusicGenres(query).Items)
            {
                names.Add(item.Name);
            }
        }

        return new JsonArray(names.Select(n => (JsonNode)n).ToArray());
    }

    /// <summary>
    /// Finds albums by name (for the rules).
    /// </summary>
    /// <param name="user">The user.</param>
    /// <param name="text">The search text.</param>
    /// <returns>The albums (id, name).</returns>
    public JsonArray Albums(User user, string? text)
        => new(AcrossLibraries(user, null, q =>
            {
                q.SearchTerm = text;
                q.IncludeItemTypes = [BaseItemKind.MusicAlbum];
                q.Limit = 20;
            }).Take(20)
            .Select(a => (JsonNode)new JsonObject
            {
                ["id"] = N(a.Id),
                ["name"] = a.ProductionYear is int y ? $"{a.Name} ({y})" : a.Name
            }).ToArray());

    /// <summary>
    /// Finds artists by name (for the rules).
    /// </summary>
    /// <param name="user">The user.</param>
    /// <param name="text">The search text.</param>
    /// <returns>The artists (id, name).</returns>
    public JsonArray Artists(User user, string? text)
        => new(ArtistsAcrossLibraries(user, text ?? string.Empty, 20)
            .Select(a => (JsonNode)new JsonObject { ["id"] = N(a.Id), ["name"] = a.Name }).ToArray());

    // ---------- playlists ----------

    private static bool CanEdit(Playlist playlist, Guid userId)
        => playlist.OwnerUserId.Equals(userId) || playlist.Shares.Any(s => s.CanEdit && s.UserId.Equals(userId));

    /// <summary>
    /// Gets the music playlists of the user.
    /// </summary>
    /// <param name="user">The user.</param>
    /// <returns>The playlists (id, name, count, automatic).</returns>
    public JsonArray Playlists(User user)
    {
        var rules = ReadRules();
        var playlists = _libraryManager.GetItemList(new InternalItemsQuery(user)
            {
                IncludeItemTypes = [BaseItemKind.Playlist],
                Recursive = true,
                OrderBy = [(ItemSortBy.SortName, SortOrder.Ascending)]
            })
            .OfType<Playlist>()
            .Where(p => p.MediaType is MediaType.Audio or MediaType.Unknown)
            .Where(p => CanEdit(p, user.Id));
        return new JsonArray(playlists.Select(p => (JsonNode)new JsonObject
        {
            ["id"] = N(p.Id),
            ["name"] = p.Name,
            ["anzahl"] = p.LinkedChildren.Length,
            ["auto"] = rules.ContainsKey(N(p.Id))
        }).ToArray());
    }

    private Playlist EditablePlaylist(User user, Guid id)
    {
        var playlist = _playlistManager.GetPlaylistForUser(id, user.Id)
            ?? throw new ResourceNotFoundException("Playlist not found");
        if (!CanEdit(playlist, user.Id))
        {
            throw new UnauthorizedAccessException("Playlist cannot be edited by this user");
        }

        return playlist;
    }

    /// <summary>
    /// Gets a playlist with its tracks and rule.
    /// </summary>
    /// <param name="user">The user.</param>
    /// <param name="id">The playlist id.</param>
    /// <returns>The playlist.</returns>
    public JsonObject Playlist(User user, Guid id)
    {
        var playlist = EditablePlaylist(user, id);
        var items = playlist.GetManageableItems().Select(i => i.Item2).Where(i => i.IsVisible(user));
        ReadRules().TryGetValue(N(id), out var rule);
        return new JsonObject
        {
            ["id"] = N(id),
            ["name"] = playlist.Name,
            ["titel"] = Tracks(items),
            ["regel"] = rule?.DeepClone()
        };
    }

    /// <summary>
    /// Creates or updates a playlist (name, tracks in this order, rule of an automatic playlist).
    /// </summary>
    /// <param name="user">The user.</param>
    /// <param name="body">id (empty = new), name, ids, regel.</param>
    /// <returns>The playlist id.</returns>
    public async Task<JsonObject> SaveAsync(User user, JsonObject body)
    {
        var name = (body["name"]?.GetValue<string>() ?? string.Empty).Trim();
        if (name.Length == 0)
        {
            name = "Neue Liste";
        }

        // only items the user may see
        var ids = (body["ids"] as JsonArray ?? [])
            .Select(n => n is JsonValue v && v.TryGetValue<string>(out var s) && Guid.TryParse(s, out var g) ? g : Guid.Empty)
            .Where(g => !g.Equals(Guid.Empty) && _libraryManager.GetItemById<BaseItem>(g, user) is not null)
            .ToList();

        Guid id;
        var idText = body["id"] is JsonValue idValue && idValue.TryGetValue<string>(out var t) ? t : null;
        if (string.IsNullOrEmpty(idText))
        {
            var created = await _playlistManager.CreatePlaylist(new PlaylistCreationRequest
            {
                Name = name,
                UserId = user.Id,
                MediaType = MediaType.Audio,
                ItemIdList = ids.Take(SaveChunk).ToList()
            }).ConfigureAwait(false);
            id = Guid.Parse(created.Id);
            await AddRestAsync(id, user.Id, ids).ConfigureAwait(false);
        }
        else
        {
            id = Guid.Parse(idText);
            EditablePlaylist(user, id);
            await ReplaceItemsAsync(id, user.Id, name, ids).ConfigureAwait(false);
        }

        lock (_rulesLock)
        {
            var rules = ReadRules();
            if (body["regel"] is JsonObject rule)
            {
                var copy = (JsonObject)rule.DeepClone();
                copy["uid"] = N(user.Id);
                rules[N(id)] = copy;
            }
            else
            {
                rules.Remove(N(id));
            }

            WriteRules(rules);
        }

        return new JsonObject { ["id"] = N(id) };
    }

    /// <summary>Sets name and all tracks in one step (no empty playlist if something fails in between).</summary>
    private async Task ReplaceItemsAsync(Guid id, Guid userId, string? name, IReadOnlyList<Guid> ids)
    {
        await _playlistManager.UpdatePlaylist(new PlaylistUpdateRequest
        {
            Id = id,
            UserId = userId,
            Name = name,
            Ids = ids.Take(SaveChunk).ToList()
        }).ConfigureAwait(false);
        await AddRestAsync(id, userId, ids).ConfigureAwait(false);
    }

    private async Task AddRestAsync(Guid id, Guid userId, IReadOnlyList<Guid> ids)
    {
        for (var i = SaveChunk; i < ids.Count; i += SaveChunk)
        {
            await _playlistManager.AddItemToPlaylistAsync(id, ids.Skip(i).Take(SaveChunk).ToList(), null, userId).ConfigureAwait(false);
        }
    }

    /// <summary>
    /// Deletes a playlist (owner or administrator) and its rule.
    /// </summary>
    /// <param name="user">The user.</param>
    /// <param name="id">The playlist id.</param>
    public void Delete(User user, Guid id)
    {
        var playlist = _playlistManager.GetPlaylistForUser(id, user.Id)
            ?? throw new ResourceNotFoundException("Playlist not found");
        if (!playlist.CanDelete(user))
        {
            throw new UnauthorizedAccessException("Playlist cannot be deleted by this user");
        }

        _libraryManager.DeleteItem(playlist, new DeleteOptions { DeleteFileLocation = true }, true);
        lock (_rulesLock)
        {
            var rules = ReadRules();
            if (rules.Remove(N(id)))
            {
                WriteRules(rules);
            }
        }
    }

    // ---------- automatic playlists ----------

    private static string Text(JsonObject rule, string name)
        => rule[name] is JsonValue v && v.TryGetValue<string>(out var s) ? s.Trim() : string.Empty;

    private static int? Number(JsonObject rule, string name)
    {
        if (rule[name] is not JsonValue v)
        {
            return null;
        }

        if (v.TryGetValue<int>(out var i))
        {
            return i;
        }

        if (v.TryGetValue<double>(out var d))
        {
            return (int)d;
        }

        return v.TryGetValue<string>(out var s) && int.TryParse(s, NumberStyles.Integer, CultureInfo.InvariantCulture, out var p) ? p : null;
    }

    private static List<Guid> Ids(JsonObject rule, string name)
        => (rule[name] as JsonArray ?? [])
            .Select(n => n is JsonObject o ? o["id"] : n)
            .Select(n => n is JsonValue v && v.TryGetValue<string>(out var s) && Guid.TryParse(s, out var g) ? g : Guid.Empty)
            .Where(g => !g.Equals(Guid.Empty))
            .ToList();

    private static List<string> Strings(JsonObject rule, string name)
        => (rule[name] as JsonArray ?? [])
            .Select(n => n is JsonValue v && v.TryGetValue<string>(out var s) ? s : null)
            .Where(s => !string.IsNullOrWhiteSpace(s))
            .Select(s => s!)
            .ToList();

    /// <summary>
    /// Gets the tracks of a rule (preview and refresh).
    /// </summary>
    /// <param name="user">The user.</param>
    /// <param name="rule">The rule.</param>
    /// <returns>The tracks.</returns>
    public IReadOnlyList<BaseItem> RuleItems(User user, JsonObject rule)
    {
        var sorting = Text(rule, "sortierung");
        if (!_sortings.TryGetValue(sorting, out var sort))
        {
            sorting = "zufall";
            sort = _sortings[sorting];
        }

        var count = Math.Clamp(Number(rule, "anzahl") ?? 100, 1, 5000);
        var libraries = Ids(rule, "bibliotheken");

        int[] years = [];
        var from = Number(rule, "jahr_von");
        var to = Number(rule, "jahr_bis");
        if (from.HasValue || to.HasValue)
        {
            var start = Math.Clamp(from ?? 1900, 1000, 3000);
            var end = Math.Clamp(to ?? DateTime.Now.Year, start, 3000);
            years = Enumerable.Range(start, end - start + 1).ToArray();
        }

        var albums = Ids(rule, "alben");
        var albumText = Text(rule, "album_text");
        if (albumText.Length > 0)
        {
            // "album contains ..." – also matches future albums (e.g. new volumes of a series)
            albums.AddRange(AcrossLibraries(user, libraries, q =>
            {
                q.SearchTerm = albumText;
                q.IncludeItemTypes = [BaseItemKind.MusicAlbum];
                q.Limit = 200;
            }).Select(a => a.Id));
        }

        if ((Ids(rule, "alben").Count > 0 || albumText.Length > 0) && albums.Count == 0)
        {
            return [];
        }

        var artists = Ids(rule, "kuenstler").ToArray();
        var genres = Strings(rule, "genres");
        var favorites = rule["favoriten"] is JsonValue f && f.TryGetValue<bool>(out var fav) && fav;
        var items = AcrossLibraries(user, libraries, q =>
        {
            q.IncludeItemTypes = [BaseItemKind.Audio];
            q.OrderBy = sort.SortBy.Select(s => (s, sort.Order)).ToArray();
            q.AlbumIds = albums.Distinct().ToArray();
            q.ArtistIds = artists;
            q.Genres = genres;
            q.Years = years;
            q.IsFavorite = favorites ? true : null;
            q.IsPlayed = sorting == "zuletzt" ? true : null;
            q.Limit = count;
        });

        // several libraries: sort and cut together
        if (MusicLibraries(user).Count(l => libraries.Count == 0 || libraries.Contains(l.Id)) > 1)
        {
            items = sorting switch
            {
                "meistgehoert" => items.OrderByDescending(i => _userDataManager.GetUserData(user, i)?.PlayCount ?? 0).ToList(),
                "neu" => items.OrderByDescending(i => i.DateCreated).ToList(),
                "zuletzt" => items.OrderByDescending(i => _userDataManager.GetUserData(user, i)?.LastPlayedDate ?? DateTime.MinValue).ToList(),
                "titel" => items.OrderBy(i => i.Album, StringComparer.CurrentCultureIgnoreCase).ThenBy(i => i.ParentIndexNumber ?? 0).ThenBy(i => i.IndexNumber ?? 0).ToList(),
                "jahr" => items.OrderBy(i => i.ProductionYear ?? 0).ThenBy(i => i.Album, StringComparer.CurrentCultureIgnoreCase).ThenBy(i => i.ParentIndexNumber ?? 0).ThenBy(i => i.IndexNumber ?? 0).ToList(),
                _ => items.OrderBy(_ => Random.Shared.Next()).ToList()
            };
        }

        return items.Take(count).ToList();
    }

    /// <summary>
    /// Gets the preview of a rule.
    /// </summary>
    /// <param name="user">The user.</param>
    /// <param name="rule">The rule.</param>
    /// <returns>The tracks.</returns>
    public JsonArray Preview(User user, JsonObject rule) => Tracks(RuleItems(user, rule));

    /// <summary>
    /// Gets the state of the last refresh.
    /// </summary>
    /// <returns>Time and message.</returns>
    public static JsonObject Status() => new() { ["auto_letzter_lauf"] = _lastRun, ["auto_meldung"] = _lastMessage };

    /// <summary>
    /// Refills automatic playlists – all, or only those of one user.
    /// Each runs with the rights of its owner; rules of deleted playlists or users are removed.
    /// </summary>
    /// <param name="onlyUser">Only the rules of this user, or <c>null</c> for all.</param>
    /// <param name="progress">The progress.</param>
    /// <param name="cancellationToken">The cancellation token.</param>
    /// <returns>A task.</returns>
    public async Task RefreshAsync(Guid? onlyUser, IProgress<double>? progress, CancellationToken cancellationToken)
    {
        await _refreshLock.WaitAsync(cancellationToken).ConfigureAwait(false);
        try
        {
            var ok = 0;
            var errors = new List<string>();
            Dictionary<string, JsonObject> rules;
            lock (_rulesLock)
            {
                rules = ReadRules();
            }

            var removed = new List<string>();
            var index = 0;
            foreach (var (key, rule) in rules)
            {
                cancellationToken.ThrowIfCancellationRequested();
                progress?.Report(100.0 * index++ / Math.Max(1, rules.Count));
                var userId = Guid.TryParse(Text(rule, "uid"), out var u) ? u : Guid.Empty;
                if (onlyUser.HasValue && !onlyUser.Value.Equals(userId))
                {
                    continue;
                }

                try
                {
                    var user = userId.Equals(Guid.Empty) ? null : _userManager.GetUserById(userId);
                    var playlist = user is null || !Guid.TryParse(key, out var id) ? null : _playlistManager.GetPlaylistForUser(id, user.Id);
                    if (user is null || playlist is null || !CanEdit(playlist, user.Id))
                    {
                        // playlist deleted in Jellyfin (or the user / the right to edit is gone) -> rule away
                        removed.Add(key);
                        continue;
                    }

                    await ReplaceItemsAsync(playlist.Id, user.Id, null, RuleItems(user, rule).Select(i => i.Id).ToList()).ConfigureAwait(false);
                    ok++;
                }
                catch (Exception ex) when (ex is not OperationCanceledException)
                {
                    _logger.LogWarning(ex, "Automatische Playlist {Id} konnte nicht aktualisiert werden", key);
                    errors.Add($"{key[..Math.Min(6, key.Length)]}: {ex.GetType().Name}");
                }
            }

            if (removed.Count > 0)
            {
                lock (_rulesLock)
                {
                    var current = ReadRules();
                    foreach (var key in removed)
                    {
                        current.Remove(key);
                    }

                    WriteRules(current);
                }
            }

            _lastRun = DateTime.Now.ToString("dd.MM.yyyy HH:mm", CultureInfo.InvariantCulture);
            _lastMessage = $"{ok} automatische Listen aktualisiert" + (errors.Count > 0 ? $", Fehler: {string.Join(", ", errors)}" : string.Empty);
            _logger.LogInformation("Playlist-Werkstatt: {Message}", _lastMessage);
            progress?.Report(100);
        }
        finally
        {
            _refreshLock.Release();
        }
    }

    /// <summary>
    /// Gets a value indicating whether there are any automatic playlists.
    /// </summary>
    /// <returns><c>true</c> if there are rules.</returns>
    public bool HasRules()
    {
        lock (_rulesLock)
        {
            return ReadRules().Count > 0;
        }
    }

    private Dictionary<string, JsonObject> ReadRules()
    {
        try
        {
            if (!File.Exists(RulesPath))
            {
                return new Dictionary<string, JsonObject>(StringComparer.Ordinal);
            }

            var root = JsonNode.Parse(File.ReadAllText(RulesPath)) as JsonObject;
            var rules = new Dictionary<string, JsonObject>(StringComparer.Ordinal);
            foreach (var (key, value) in root ?? [])
            {
                if (value is JsonObject o)
                {
                    rules[key] = (JsonObject)o.DeepClone();
                }
            }

            return rules;
        }
        catch (Exception ex) when (ex is IOException or JsonException)
        {
            _logger.LogWarning(ex, "Playlist-Werkstatt: Regeln konnten nicht gelesen werden");
            return new Dictionary<string, JsonObject>(StringComparer.Ordinal);
        }
    }

    private void WriteRules(Dictionary<string, JsonObject> rules)
    {
        var root = new JsonObject();
        foreach (var (key, value) in rules)
        {
            root[key] = value.DeepClone();
        }

        Directory.CreateDirectory(_appPaths.DataPath);
        var tmp = RulesPath + ".tmp";
        File.WriteAllText(tmp, root.ToJsonString(new JsonSerializerOptions { WriteIndented = true }));
        File.Move(tmp, RulesPath, true);
    }

    // ---------- import (M3U/M3U8, CSV e.g. Spotify export, text "artist – title") ----------

    [GeneratedRegex(@"\s*[\(\[][^\)\]]*[\)\]]")]
    private static partial Regex BracketsRegex();

    [GeneratedRegex(@"\b(feat|ft|featuring)\b.*")]
    private static partial Regex FeatRegex();

    [GeneratedRegex(@"\s-\s(remaster(ed)?|live|radio edit|single version|mono|stereo)\b.*")]
    private static partial Regex VersionRegex();

    [GeneratedRegex(@"[^a-z0-9]+")]
    private static partial Regex NonAlnumRegex();

    [GeneratedRegex(@"\.[a-z0-9]{2,4}$", RegexOptions.IgnoreCase)]
    private static partial Regex ExtensionRegex();

    [GeneratedRegex(@"[\\/]")]
    private static partial Regex SlashRegex();

    [GeneratedRegex(@"^\s*\d+[\.\)]?\s+")]
    private static partial Regex NumberingRegex();

    [GeneratedRegex(@"\s+[-–—]\s+")]
    private static partial Regex DashRegex();

    [GeneratedRegex("track|titel|title|song|name")]
    private static partial Regex HeaderRegex();

    /// <summary>Normalizes a title/artist for comparing: ASCII, lower case, without "(Remastered)", "feat." etc.</summary>
    private static string Normalize(string? text)
    {
        var decomposed = (text ?? string.Empty).Normalize(NormalizationForm.FormKD);
        var ascii = new StringBuilder(decomposed.Length);
        foreach (var c in decomposed)
        {
            if (c < 128)
            {
                ascii.Append(char.ToLowerInvariant(c));
            }
        }

        var s = BracketsRegex().Replace(ascii.ToString(), " ");
        s = FeatRegex().Replace(s, " ");
        s = VersionRegex().Replace(s, " ");
        return string.Join(' ', NonAlnumRegex().Replace(s, " ").Split(' ', StringSplitOptions.RemoveEmptyEntries));
    }

    private static string FileStem(string? path)
        => ExtensionRegex().Replace(SlashRegex().Split(path ?? string.Empty)[^1], string.Empty);

    private static List<string> SplitCsvLine(string line, char separator)
    {
        var fields = new List<string>();
        var current = new StringBuilder();
        var quoted = false;
        for (var i = 0; i < line.Length; i++)
        {
            var c = line[i];
            if (quoted)
            {
                if (c == '"' && i + 1 < line.Length && line[i + 1] == '"')
                {
                    current.Append('"');
                    i++;
                }
                else if (c == '"')
                {
                    quoted = false;
                }
                else
                {
                    current.Append(c);
                }
            }
            else if (c == '"')
            {
                quoted = true;
            }
            else if (c == separator)
            {
                fields.Add(current.ToString());
                current.Clear();
            }
            else
            {
                current.Append(c);
            }
        }

        fields.Add(current.ToString());
        return fields;
    }

    /// <summary>File/text -> (artist, title, file name, original line).</summary>
    private static List<(string Artist, string Title, string File, string Raw)> Entries(string text, string fileName)
    {
        var lines = text.Replace("\uFEFF", string.Empty, StringComparison.Ordinal).Split('\n').Select(l => l.Trim()).ToList();
        var result = new List<(string, string, string, string)>();
        var isM3u = lines.Take(5).Any(l => l.StartsWith("#EXTM3U", StringComparison.OrdinalIgnoreCase) || l.StartsWith("#EXTINF", StringComparison.OrdinalIgnoreCase))
            || fileName.EndsWith(".m3u", StringComparison.OrdinalIgnoreCase) || fileName.EndsWith(".m3u8", StringComparison.OrdinalIgnoreCase);
        if (isM3u)
        {
            string? info = null;
            foreach (var line in lines)
            {
                if (line.StartsWith("#EXTINF", StringComparison.OrdinalIgnoreCase))
                {
                    var comma = line.IndexOf(',', StringComparison.Ordinal);
                    info = comma >= 0 ? line[(comma + 1)..].Trim() : string.Empty;
                }
                else if (line.Length > 0 && !line.StartsWith('#'))
                {
                    var file = FileStem(line);
                    var parts = info is not null && info.Contains(" - ", StringComparison.Ordinal) ? info.Split(" - ", 2) : [string.Empty, info ?? string.Empty];
                    result.Add((parts[0], parts[1], file, string.IsNullOrEmpty(info) ? file : info));
                    info = null;
                }
            }

            return result;
        }

        var header = lines.Count > 0 ? lines[0].ToLowerInvariant() : string.Empty;
        if ((header.Contains(',', StringComparison.Ordinal) || header.Contains(';', StringComparison.Ordinal) || header.Contains('\t', StringComparison.Ordinal)) && HeaderRegex().IsMatch(header))
        {
            var separator = new[] { ',', ';', '\t' }.MaxBy(c => header.Count(h => h == c));
            var names = SplitCsvLine(lines[0], separator).Select(n => n.Trim().ToLowerInvariant()).ToList();
            int Column(params string[] wanted)
            {
                var exact = names.FindIndex(n => wanted.Contains(n));
                return exact >= 0 ? exact : names.FindIndex(n => wanted.Any(w => n.Contains(w, StringComparison.Ordinal)));
            }

            var titleColumn = Column("track name", "titel", "title", "song", "name", "track");
            var artistColumn = Column("artist name(s)", "artist name", "artist", "künstler", "interpret", "artists");
            foreach (var line in lines.Skip(1).Where(l => l.Length > 0))
            {
                var fields = SplitCsvLine(line, separator);
                var title = titleColumn >= 0 && titleColumn < fields.Count ? fields[titleColumn].Trim() : string.Empty;
                var artist = artistColumn >= 0 && artistColumn < fields.Count ? fields[artistColumn].Trim() : string.Empty;
                if (title.Length > 0)
                {
                    var first = artist.Split(';')[0].Split(',')[0];
                    result.Add((first, title, string.Empty, artist.Length > 0 ? $"{artist} – {title}" : title));
                }
            }

            return result;
        }

        foreach (var line in lines)
        {
            if (line.Length == 0 || line.StartsWith('#'))
            {
                continue;
            }

            var withoutNumber = NumberingRegex().Replace(line, string.Empty);
            var parts = DashRegex().Split(withoutNumber, 2);
            result.Add(parts.Length == 2 ? (parts[0], parts[1], string.Empty, line) : (string.Empty, withoutNumber, string.Empty, line));
        }

        return result;
    }

    /// <summary>
    /// Matches an imported list against the user's music.
    /// </summary>
    /// <param name="user">The user.</param>
    /// <param name="text">The file content.</param>
    /// <param name="fileName">The file name.</param>
    /// <returns>Found tracks, missing lines and the number of lines.</returns>
    public JsonObject Import(User user, string text, string fileName)
    {
        var entries = Entries(text, fileName).Take(2000).ToList();
        var library = AcrossLibraries(user, null, q => q.IncludeItemTypes = [BaseItemKind.Audio]);
        var byTitle = new Dictionary<string, List<BaseItem>>(StringComparer.Ordinal);
        var byFile = new Dictionary<string, BaseItem>(StringComparer.Ordinal);
        var normalizedNames = new Dictionary<Guid, string>();
        foreach (var item in library)
        {
            var normalized = Normalize(item.Name);
            normalizedNames[item.Id] = normalized;
            if (!byTitle.TryGetValue(normalized, out var list))
            {
                byTitle[normalized] = list = [];
            }

            list.Add(item);
            var stem = FileStem(item.Path).ToLowerInvariant();
            if (stem.Length > 0)
            {
                byFile.TryAdd(stem, item);
            }
        }

        static bool ArtistMatches(BaseItem item, string artist)
        {
            var wanted = Normalize(artist).Split(' ', StringSplitOptions.RemoveEmptyEntries).ToHashSet();
            if (wanted.Count == 0)
            {
                return true;
            }

            var audio = item as Audio;
            var names = (audio?.Artists ?? []).Concat(audio?.AlbumArtists ?? []);
            var actual = Normalize(string.Join(' ', names)).Split(' ', StringSplitOptions.RemoveEmptyEntries).ToHashSet();
            return wanted.Intersect(actual).Count() >= Math.Max(1, wanted.Count / 2);
        }

        var found = new List<BaseItem>();
        var missing = new JsonArray();
        var seen = new HashSet<Guid>();
        foreach (var (artist, title, file, raw) in entries)
        {
            BaseItem? hit = null;
            if (file.Length > 0)
            {
                byFile.TryGetValue(file.ToLowerInvariant(), out hit);
            }

            // also try "title – artist"
            var candidates = artist.Length > 0 ? new List<(string, string)> { (artist, title), (title, artist) } : [(string.Empty, title)];
            if (hit is null && artist.Length == 0 && file.Contains(" - ", StringComparison.Ordinal))
            {
                var parts = file.Split(" - ", 2);
                candidates.Add((parts[0], parts[1]));
                candidates.Add((parts[1], parts[0]));
            }

            foreach (var (a, t) in candidates)
            {
                if (hit is not null)
                {
                    break;
                }

                var list = byTitle.GetValueOrDefault(Normalize(t)) ?? [];
                hit = list.FirstOrDefault(x => ArtistMatches(x, a)) ?? (a.Length == 0 && list.Count == 1 ? list[0] : null);
            }

            // partial match: title starts the same and the artist matches
            if (hit is null && artist.Length > 0)
            {
                var normalized = Normalize(title);
                if (normalized.Length >= 4)
                {
                    hit = library.FirstOrDefault(x =>
                    {
                        var name = normalizedNames[x.Id];
                        return name.Length >= 4
                            && (name.StartsWith(normalized, StringComparison.Ordinal) || normalized.StartsWith(name, StringComparison.Ordinal))
                            && ArtistMatches(x, artist);
                    });
                }
            }

            if (hit is null)
            {
                missing.Add(raw);
            }
            else if (seen.Add(hit.Id))
            {
                found.Add(hit);
            }
        }

        return new JsonObject { ["gefunden"] = Tracks(found), ["fehlt"] = missing, ["zeilen"] = entries.Count };
    }
}
