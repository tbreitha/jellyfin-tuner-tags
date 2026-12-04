using System;
using System.IO;
using System.Runtime.InteropServices;
using System.Threading;
using System.Threading.Tasks;
using Microsoft.Extensions.Logging;
using Microsoft.Win32.SafeHandles;

namespace Jellyfin.LiveTv.TunerHosts;

/// <summary>
/// Keeps the buffer file of a shared live stream small: readers only use the end of the file
/// (see <see cref="LiveStream"/>, they start 20 KB before the end), so older data is released by punching
/// a hole into the file (Linux fallocate). The file keeps its size and offsets, but only the last
/// <see cref="KeepBytes"/> occupy disk space. Without this the file grows for the whole session (about 2-3 GB per hour).
/// </summary>
internal static class LiveBufferTrimmer
{
    /// <summary>
    /// Data kept on disk: 1 GB (about 25 minutes of an HD channel); override with JELLYFIN_TT_LIVEBUFFER_MB.
    /// </summary>
    public static readonly long KeepBytes =
        long.TryParse(Environment.GetEnvironmentVariable("JELLYFIN_TT_LIVEBUFFER_MB"), out var mb) && mb > 0 ? mb << 20 : 1L << 30;

    private const int FallocFlKeepSize = 0x01;
    private const int FallocFlPunchHole = 0x02;
    private const long BlockSize = 4096;

    /// <summary>
    /// Releases old data every 30 seconds until <paramref name="cancellationToken"/> is canceled.
    /// </summary>
    /// <param name="file">The buffer file (being written).</param>
    /// <param name="logger">Logger.</param>
    /// <param name="cancellationToken">Ends trimming (stream closed).</param>
    /// <returns>A task.</returns>
    public static async Task RunAsync(FileStream file, ILogger logger, CancellationToken cancellationToken)
    {
        if (!OperatingSystem.IsLinux())
        {
            return;
        }

        long released = 0;
        try
        {
            while (!cancellationToken.IsCancellationRequested)
            {
                await Task.Delay(TimeSpan.FromSeconds(30), cancellationToken).ConfigureAwait(false);

                long length;
                try
                {
                    length = file.Length;
                }
                catch (ObjectDisposedException)
                {
                    return;
                }

                var end = (length - KeepBytes) / BlockSize * BlockSize;
                if (end <= released)
                {
                    continue;
                }

                if (Fallocate(file.SafeFileHandle, FallocFlPunchHole | FallocFlKeepSize, released, end - released) != 0)
                {
                    logger.LogWarning("Live buffer trimming not possible (errno {Errno}) - file keeps growing", Marshal.GetLastPInvokeError());
                    return;
                }

                released = end;
                logger.LogDebug("Live buffer: released {Released} MB, keeping the last {Keep} MB", released >> 20, KeepBytes >> 20);
            }
        }
        catch (OperationCanceledException)
        {
        }
        catch (ObjectDisposedException)
        {
        }
    }

    [DllImport("libc", EntryPoint = "fallocate", SetLastError = true)]
    [DefaultDllImportSearchPaths(DllImportSearchPath.SafeDirectories)]
    private static extern int Fallocate(SafeFileHandle fd, int mode, long offset, long len);
}
