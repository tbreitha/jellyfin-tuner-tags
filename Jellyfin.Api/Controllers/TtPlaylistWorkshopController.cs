using System;
using System.IO;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Threading.Tasks;
using Jellyfin.Api.Extensions;
using Jellyfin.Database.Implementations.Entities;
using MediaBrowser.Common.Configuration;
using MediaBrowser.Common.Extensions;
using MediaBrowser.Controller.Library;
using MediaBrowser.Controller.Playlists;
using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Http;
using Microsoft.AspNetCore.Mvc;
using Microsoft.Extensions.Logging;

namespace Jellyfin.Api.Controllers;

/// <summary>
/// Tuner-Tags: Playlist-Werkstatt – page and API for building music playlists quickly and for automatic playlists.
/// Everything runs with the rights of the logged-in user (Authorization header as for every Jellyfin API call).
/// </summary>
[Route("TtPlaylistWorkshop")]
[Authorize]
[ApiExplorerSettings(IgnoreApi = true)]
public class TtPlaylistWorkshopController : BaseJellyfinApiController
{
    private const string PageResource = "Jellyfin.Api.TtPlaylistWorkshop.index.html";
    private const int MaxImportChars = 3_000_000;

    private readonly IUserManager _userManager;
    private readonly TtPlaylistWorkshop _workshop;

    /// <summary>
    /// Initializes a new instance of the <see cref="TtPlaylistWorkshopController"/> class.
    /// </summary>
    /// <param name="libraryManager">The library manager.</param>
    /// <param name="playlistManager">The playlist manager.</param>
    /// <param name="userManager">The user manager.</param>
    /// <param name="userDataManager">The user data manager.</param>
    /// <param name="appPaths">The application paths.</param>
    /// <param name="logger">The logger.</param>
    public TtPlaylistWorkshopController(
        ILibraryManager libraryManager,
        IPlaylistManager playlistManager,
        IUserManager userManager,
        IUserDataManager userDataManager,
        IApplicationPaths appPaths,
        ILogger<TtPlaylistWorkshopController> logger)
    {
        _userManager = userManager;
        _workshop = new TtPlaylistWorkshop(libraryManager, playlistManager, userManager, userDataManager, appPaths, logger);
    }

    /// <summary>
    /// Gets the page of the Playlist-Werkstatt (the login comes from the Jellyfin web client).
    /// </summary>
    /// <returns>The page.</returns>
    [HttpGet("")]
    [AllowAnonymous]
    [Produces("text/html")]
    public ActionResult Page()
    {
        using var stream = typeof(TtPlaylistWorkshopController).Assembly.GetManifestResourceStream(PageResource);
        if (stream is null)
        {
            return NotFound();
        }

        using var reader = new StreamReader(stream);
        Response.Headers.CacheControl = "no-cache";
        return Content(reader.ReadToEnd(), "text/html; charset=utf-8");
    }

    /// <summary>Search over artists, albums and tracks.</summary>
    /// <param name="q">The search text.</param>
    /// <returns>Artists, albums and tracks.</returns>
    [HttpGet("api/suche")]
    public ActionResult Search([FromQuery] string? q) => Run(user => _workshop.Search(user, q));

    /// <summary>All tracks of an album or artist.</summary>
    /// <param name="art"><c>album</c> or <c>kuenstler</c>.</param>
    /// <param name="id">The id.</param>
    /// <returns>The tracks.</returns>
    [HttpGet("api/titel")]
    public ActionResult Tracks([FromQuery] string? art, [FromQuery] Guid id) => Run(user => _workshop.TracksOf(user, art, id));

    /// <summary>The music playlists the user can edit.</summary>
    /// <returns>The playlists.</returns>
    [HttpGet("api/listen")]
    public ActionResult Playlists() => Run(_workshop.Playlists);

    /// <summary>A playlist with tracks and rule.</summary>
    /// <param name="id">The playlist id.</param>
    /// <returns>The playlist.</returns>
    [HttpGet("api/liste/{id}")]
    public ActionResult Playlist([FromRoute] Guid id) => Run(user => _workshop.Playlist(user, id));

    /// <summary>Deletes a playlist.</summary>
    /// <param name="id">The playlist id.</param>
    /// <returns>Ok.</returns>
    [HttpDelete("api/liste/{id}")]
    public ActionResult DeletePlaylist([FromRoute] Guid id) => Run(user =>
    {
        _workshop.Delete(user, id);
        return new JsonObject { ["ok"] = true };
    });

    /// <summary>The music genres.</summary>
    /// <returns>The genres.</returns>
    [HttpGet("api/genres")]
    public ActionResult Genres() => Run(_workshop.Genres);

    /// <summary>The music libraries.</summary>
    /// <returns>The libraries.</returns>
    [HttpGet("api/bibliotheken")]
    public ActionResult Libraries() => Run(_workshop.Libraries);

    /// <summary>Albums by name.</summary>
    /// <param name="q">The search text.</param>
    /// <returns>The albums.</returns>
    [HttpGet("api/alben")]
    public ActionResult Albums([FromQuery] string? q) => Run(user => _workshop.Albums(user, q));

    /// <summary>Artists by name.</summary>
    /// <param name="q">The search text.</param>
    /// <returns>The artists.</returns>
    [HttpGet("api/kuenstler")]
    public ActionResult Artists([FromQuery] string? q) => Run(user => _workshop.Artists(user, q));

    /// <summary>State of the last refresh of the automatic playlists.</summary>
    /// <returns>The state.</returns>
    [HttpGet("api/status")]
    public ActionResult Status() => Run(_ => TtPlaylistWorkshop.Status());

    /// <summary>Creates or updates a playlist.</summary>
    /// <returns>The playlist id.</returns>
    [HttpPost("api/speichern")]
    public async Task<ActionResult> Save()
    {
        var body = await ReadBodyAsync().ConfigureAwait(false);
        return await RunAsync(async user => await _workshop.SaveAsync(user, body).ConfigureAwait(false)).ConfigureAwait(false);
    }

    /// <summary>Preview of the tracks of a rule.</summary>
    /// <returns>The tracks.</returns>
    [HttpPost("api/vorschau")]
    public async Task<ActionResult> Preview()
    {
        var body = await ReadBodyAsync().ConfigureAwait(false);
        return Run(user => _workshop.Preview(user, body));
    }

    /// <summary>Matches an imported list (M3U, CSV, text) against the library.</summary>
    /// <returns>Found and missing tracks.</returns>
    [HttpPost("api/import")]
    public async Task<ActionResult> Import()
    {
        var body = await ReadBodyAsync().ConfigureAwait(false);
        var text = body["text"] is JsonValue t && t.TryGetValue<string>(out var s) ? s : string.Empty;
        var fileName = body["dateiname"] is JsonValue f && f.TryGetValue<string>(out var n) ? n : string.Empty;
        if (text.Length > MaxImportChars)
        {
            text = text[..MaxImportChars];
        }

        return Run(user => _workshop.Import(user, text, fileName));
    }

    /// <summary>Refills the automatic playlists of the calling user now.</summary>
    /// <returns>Ok.</returns>
    [HttpPost("api/auto-jetzt")]
    public async Task<ActionResult> RefreshNow()
    {
        return await RunAsync(async user =>
        {
            await _workshop.RefreshAsync(user.Id, null, HttpContext.RequestAborted).ConfigureAwait(false);
            return TtPlaylistWorkshop.Status();
        }).ConfigureAwait(false);
    }

    private async Task<JsonObject> ReadBodyAsync()
    {
        try
        {
            return await JsonNode.ParseAsync(Request.Body).ConfigureAwait(false) as JsonObject ?? [];
        }
        catch (JsonException)
        {
            return [];
        }
    }

    private User? CurrentUser() => _userManager.GetUserById(User.GetUserId());

    private ContentResult Json(int status, JsonNode? node) => new()
    {
        StatusCode = status,
        ContentType = "application/json; charset=utf-8",
        Content = node?.ToJsonString() ?? "null"
    };

    private ContentResult Error(Exception ex) => ex switch
    {
        ResourceNotFoundException => Json(StatusCodes.Status404NotFound, new JsonObject { ["fehler"] = "Nicht gefunden" }),
        UnauthorizedAccessException => Json(StatusCodes.Status403Forbidden, new JsonObject { ["fehler"] = "Keine Berechtigung für diese Playlist" }),
        ArgumentException or FormatException => Json(StatusCodes.Status400BadRequest, new JsonObject { ["fehler"] = ex.Message }),
        _ => throw ex
    };

    private ActionResult Run(Func<User, JsonNode?> action)
    {
        var user = CurrentUser();
        if (user is null)
        {
            return Json(StatusCodes.Status401Unauthorized, new JsonObject { ["fehler"] = "Bitte in Jellyfin anmelden" });
        }

        try
        {
            return Json(StatusCodes.Status200OK, action(user));
        }
        catch (Exception ex) when (ex is ResourceNotFoundException or UnauthorizedAccessException or ArgumentException or FormatException)
        {
            return Error(ex);
        }
    }

    private async Task<ActionResult> RunAsync(Func<User, Task<JsonNode?>> action)
    {
        var user = CurrentUser();
        if (user is null)
        {
            return Json(StatusCodes.Status401Unauthorized, new JsonObject { ["fehler"] = "Bitte in Jellyfin anmelden" });
        }

        try
        {
            return Json(StatusCodes.Status200OK, await action(user).ConfigureAwait(false));
        }
        catch (Exception ex) when (ex is ResourceNotFoundException or UnauthorizedAccessException or ArgumentException or FormatException)
        {
            return Error(ex);
        }
    }
}
