using System;
using System.Collections.Generic;
using System.Threading;
using System.Threading.Tasks;
using MediaBrowser.Common.Configuration;
using MediaBrowser.Controller.Library;
using MediaBrowser.Controller.Playlists;
using MediaBrowser.Model.Globalization;
using MediaBrowser.Model.Tasks;
using Microsoft.Extensions.Logging;

namespace Emby.Server.Implementations.ScheduledTasks.Tasks;

/// <summary>
/// Tuner-Tags: refills the automatic playlists of the Playlist-Werkstatt (every 6 hours by default).
/// Each playlist is filled with the rights of its owner – no API key needed.
/// </summary>
public class TtSmartPlaylistsTask : IScheduledTask
{
    private readonly ILocalizationManager _localization;
    private readonly TtPlaylistWorkshop _workshop;

    /// <summary>
    /// Initializes a new instance of the <see cref="TtSmartPlaylistsTask"/> class.
    /// </summary>
    /// <param name="localization">The localization manager.</param>
    /// <param name="libraryManager">The library manager.</param>
    /// <param name="playlistManager">The playlist manager.</param>
    /// <param name="userManager">The user manager.</param>
    /// <param name="userDataManager">The user data manager.</param>
    /// <param name="appPaths">The application paths.</param>
    /// <param name="logger">The logger.</param>
    public TtSmartPlaylistsTask(
        ILocalizationManager localization,
        ILibraryManager libraryManager,
        IPlaylistManager playlistManager,
        IUserManager userManager,
        IUserDataManager userDataManager,
        IApplicationPaths appPaths,
        ILogger<TtSmartPlaylistsTask> logger)
    {
        _localization = localization;
        _workshop = new TtPlaylistWorkshop(libraryManager, playlistManager, userManager, userDataManager, appPaths, logger);
    }

    /// <inheritdoc />
    public string Name => "Automatische Playlists aktualisieren";

    /// <inheritdoc />
    public string Key => "TtSmartPlaylists";

    /// <inheritdoc />
    public string Description => "Füllt die automatischen Playlists der Playlist-Werkstatt nach ihren Regeln neu (Künstler, Alben, Genres, Jahre, Favoriten, Sortierung).";

    /// <inheritdoc />
    public string Category => _localization.GetLocalizedString("TasksLibraryCategory");

    /// <inheritdoc />
    public Task ExecuteAsync(IProgress<double> progress, CancellationToken cancellationToken)
        => _workshop.HasRules() ? _workshop.RefreshAsync(null, progress, cancellationToken) : Task.CompletedTask;

    /// <inheritdoc />
    public IEnumerable<TaskTriggerInfo> GetDefaultTriggers()
    {
        yield return new TaskTriggerInfo
        {
            Type = TaskTriggerInfoType.IntervalTrigger,
            IntervalTicks = TimeSpan.FromHours(6).Ticks
        };
    }
}
