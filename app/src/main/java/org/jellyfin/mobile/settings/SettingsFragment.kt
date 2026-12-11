package org.jellyfin.mobile.settings

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import de.Maxr1998.modernpreferences.Preference
import de.Maxr1998.modernpreferences.PreferencesAdapter
import de.Maxr1998.modernpreferences.helpers.categoryHeader
import de.Maxr1998.modernpreferences.helpers.checkBox
import de.Maxr1998.modernpreferences.helpers.defaultOnCheckedChange
import de.Maxr1998.modernpreferences.helpers.defaultOnClick
import de.Maxr1998.modernpreferences.helpers.defaultOnSelectionChange
import de.Maxr1998.modernpreferences.helpers.onClick
import de.Maxr1998.modernpreferences.helpers.pref
import de.Maxr1998.modernpreferences.helpers.screen
import de.Maxr1998.modernpreferences.helpers.seekBar
import de.Maxr1998.modernpreferences.helpers.singleChoice
import de.Maxr1998.modernpreferences.preferences.CheckBoxPreference
import de.Maxr1998.modernpreferences.preferences.choice.SelectionItem
import org.jellyfin.mobile.R
import org.jellyfin.mobile.app.AppPreferences
import org.jellyfin.mobile.app.StorageManager
import org.jellyfin.mobile.databinding.FragmentSettingsBinding
import org.jellyfin.mobile.downloads.DownloadMethod
import org.jellyfin.mobile.tt.auto.TtLiveController
import org.jellyfin.mobile.tt.auto.TtLiveTv
import org.jellyfin.mobile.utils.BackPressInterceptor
import org.jellyfin.mobile.utils.Constants
import org.jellyfin.mobile.utils.applyWindowInsetsAsMargins
import org.jellyfin.mobile.utils.extensions.requireMainActivity
import org.jellyfin.mobile.utils.isPackageInstalled
import org.jellyfin.mobile.utils.withThemedContext
import org.koin.android.ext.android.inject
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.mobile.tt.TtBackup
import org.jellyfin.mobile.tt.TtInstall
import org.jellyfin.mobile.tt.auto.TtFavorites

class SettingsFragment : Fragment(), BackPressInterceptor {

    private val appPreferences: AppPreferences by inject()
    private val apiClient: org.jellyfin.sdk.api.client.ApiClient by inject()
    private val storageManager: StorageManager by inject()

    private val storageLocationPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            val changed = storageManager.changeStorageLocation(uri)

            // Update preference
            if (changed && ::downloadLocationPreference.isInitialized) {
                downloadLocationPreference.summary = storageManager.getStorageLocation()?.name
                downloadLocationPreference.requestRebindAndHighlight()
            }
        }
    }

    // Tuner-Tags: Fahrt-Sperre eingeschaltet -> „Live TV + Karte“ erkennt die Fahrt per GPS und braucht den genauen Standort
    // Tuner-Tags: Android-Auto-Einstellungen sichern / zurückholen
    private val exportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) exportSettings(uri)
    }
    private val importLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importSettings(uri)
    }

    private fun exportSettings(uri: android.net.Uri) {
        viewLifecycleOwner.lifecycleScope.launch {
            val server = apiClient.baseUrl
            val result = runCatching { withContext(Dispatchers.IO) { TtBackup.export(requireContext(), uri, server) } }
            android.widget.Toast.makeText(
                requireContext(),
                result.fold({ "Gesichert ($it Einträge) – vor dem Neuinstallieren gut aufheben." }, { "Sichern fehlgeschlagen: ${it.message}" }),
                android.widget.Toast.LENGTH_LONG,
            ).show()
        }
    }

    private fun importSettings(uri: android.net.Uri) {
        viewLifecycleOwner.lifecycleScope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { TtBackup.import(requireContext(), uri) } }
            val message = result.fold(
                { r ->
                    "${r.count} Einstellungen übernommen (${r.m3uLists} M3U-Listen)." +
                        (r.server?.let { "\n\nServer-Adresse aus der Sicherung: $it\nDie Anmeldung beim Server wird nicht gesichert – bitte in der App anmelden." } ?: "")
                },
                { "Zurückholen fehlgeschlagen: ${it.message}" },
            )
            android.app.AlertDialog.Builder(requireContext())
                .setTitle("Einstellungen zurückholen")
                .setMessage(message)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
    }

    private fun editFavorites() {
        val context = requireContext()
        val favs = TtFavorites.favorites(context)
        if (favs.isEmpty()) {
            android.app.AlertDialog.Builder(context)
                .setTitle("Favoriten im Auto")
                .setMessage("Noch keine Favoriten. Im Auto in der Senderliste oben „☆ … als Favorit merken“ antippen.")
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        val checked = BooleanArray(favs.size)
        android.app.AlertDialog.Builder(context)
            .setTitle("Favoriten entfernen")
            .setMultiChoiceItems(favs.map { f -> f.name + (f.list?.let { " ($it)" } ?: "") }.toTypedArray(), checked) { _, i, on -> checked[i] = on }
            .setPositiveButton("Entfernen") { _, _ ->
                TtFavorites.remove(context, favs.filterIndexed { i, _ -> checked[i] }.map { it.key }.toSet())
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private val locationPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        // kein genauer Standort (abgelehnt, nur „ungefähr“ oder Dialog gesperrt): App-Einstellungen öffnen
        if (!hasFineLocation()) {
            runCatching {
                startActivity(
                    Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                        .setData(android.net.Uri.fromParts("package", requireContext().packageName, null)),
                )
            }
        }
    }

    private fun hasFineLocation() =
        requireContext().checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private val settingsAdapter: PreferencesAdapter by lazy { PreferencesAdapter(buildSettingsScreen()) }
    private lateinit var startLandscapeVideoInLandscapePreference: CheckBoxPreference
    private lateinit var swipeGesturesPreference: CheckBoxPreference
    private lateinit var pressSpeedUpPreference: CheckBoxPreference
    private lateinit var rememberBrightnessPreference: Preference
    private lateinit var backgroundAudioPreference: Preference
    private lateinit var horizontalGesturePreference: Preference
    private lateinit var directPlayAssPreference: Preference
    private lateinit var networkBufferPreference: Preference
    private lateinit var externalPlayerChoicePreference: Preference
    private lateinit var downloadLocationPreference: Preference

    init {
        Preference.Config.titleMaxLines = 2
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val localInflater = inflater.withThemedContext(requireContext(), R.style.AppTheme_Settings)
        val binding = FragmentSettingsBinding.inflate(localInflater, container, false)
        binding.root.applyWindowInsetsAsMargins()
        binding.toolbar.setTitle(R.string.activity_name_settings)
        requireMainActivity().apply {
            setSupportActionBar(binding.toolbar)
            supportActionBar?.setDisplayHomeAsUpEnabled(true)
        }
        binding.recyclerView.adapter = settingsAdapter
        return binding.root
    }

    override fun onInterceptBackPressed(): Boolean {
        return settingsAdapter.goBack()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        requireMainActivity().setSupportActionBar(null)
    }

    @Suppress("LongMethod")
    private fun buildSettingsScreen() = screen(requireContext()) {
        collapseIcon = true
        // Tuner-Tags: Android Auto (Jellyfin AA Live TV)
        categoryHeader(PREF_CATEGORY_ANDROID_AUTO) {
            title = "Android Auto"
        }
        checkBox(TtLiveController.PREF_DRIVE_LOCK) {
            title = "Fahrt-Sperre (Bild nur im Stand)"
            summary = "Aus – das Bild läuft auch während der Fahrt. Nur für Beifahrer und Mitfahrer hinten; " +
                "der Fahrer darf während der Fahrt kein Video sehen (§ 23 Abs. 1a StVO)."
            summaryOn = "An – während der Fahrt nur Ton, das Bild kommt im Stand zurück. " +
                "„Watchify“ erkennt die Fahrt per GPS und braucht dafür den genauen Standort."
            defaultValue = false
            defaultOnCheckedChange { checked ->
                if (checked && !hasFineLocation()) {
                    locationPermission.launch(
                        arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION),
                    )
                }
                if (!checked) {
                    android.app.AlertDialog.Builder(requireContext())
                        .setTitle("Fahrt-Sperre ausgeschaltet")
                        .setMessage(TtLiveController.LOCK_OFF)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }
        }
        pref(PREF_TT_TILE_ORDER) {
            title = "Kacheln im Auto anordnen"
            summary = "Reihenfolge der Übersicht ändern und Kacheln ausblenden (im Auto auch per Halten + Ziehen)."
            onClick {
                startActivity(android.content.Intent(requireContext(), org.jellyfin.mobile.tt.auto.TtTileOrderActivity::class.java))
                false
            }
        }
        pref(PREF_TT_INSTALL) {
            title = "Installation für Android Auto"
            summary = TtInstall.sourceText(requireContext())
            onClick {
                TtInstall.openGuide(requireContext())
                false
            }
        }
        pref(PREF_TT_UPDATE) {
            title = "Nach Updates suchen"
            summary = "Installiert: ${org.jellyfin.mobile.BuildConfig.VERSION_NAME}. " +
                if (TtInstall.kingInstallerAvailable(requireContext())) "Neue Versionen werden direkt an KingInstaller übergeben." else "Neue Versionen werden normal installiert."
            onClick {
                android.widget.Toast.makeText(requireContext(), "Suche nach Updates …", android.widget.Toast.LENGTH_SHORT).show()
                viewLifecycleOwner.lifecycleScope.launch { TtInstall.manualCheck(requireActivity()) }
                false
            }
        }
        pref(PREF_TT_FAVORITES) {
            title = "Favoriten im Auto"
            summary = "Im Auto in jeder Senderliste oben „☆ als Favorit merken“. Hier entfernen."
            onClick {
                editFavorites()
                false
            }
        }
        pref(PREF_TT_EXPORT) {
            title = "Einstellungen exportieren"
            summary = "M3U-Listen, Favoriten, Fahrt-Sperre, Ton-Versatz usw. als Datei sichern – z. B. vor dem Neuinstallieren mit KingInstaller."
            onClick {
                exportLauncher.launch(TtBackup.fileName())
                false
            }
        }
        pref(PREF_TT_IMPORT) {
            title = "Einstellungen importieren"
            summary = "Gesicherte Datei wieder einlesen."
            onClick {
                importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                false
            }
        }
        pref(PREF_TT_M3U_LISTS) {
            title = "TV-Listen (M3U)"
            summary = "Listen mit Name und Adresse anlegen – im Auto unter „TV-Listen (M3U)“, spielen direkt ohne Jellyfin-Server."
            onClick {
                startActivity(Intent(requireContext(), org.jellyfin.mobile.tt.auto.TtM3uListsActivity::class.java))
                false
            }
        }
        seekBar(TtLiveTv.PREF_AUDIO_OFFSET) {
            title = "Ton-Versatz im Auto"
            summary = "Kommt der Ton im Auto zu spät, einen negativen Wert wählen (Ton früher). Gilt für alle Sender."
            min = -TtLiveTv.MAX_AUDIO_OFFSET
            max = TtLiveTv.MAX_AUDIO_OFFSET
            step = 20
            default = 0
            formatter = { ms ->
                when {
                    ms == 0 -> "0 ms"
                    ms < 0 -> "$ms ms (früher)"
                    else -> "+$ms ms (später)"
                }
            }
        }
        pref(PREF_TT_RTL_LOGIN) {
            title = "RTL+-Anmeldung"
            summary = "Mit dem eigenen RTL+-Abo anmelden (Login-Seite von RTL) – dann laufen im Auto die RTL+-Sender des Abos " +
                "(bis 720p). Watchify zählt bei RTL+ als ein Gerät."
            onClick {
                startActivity(Intent(requireContext(), org.jellyfin.mobile.tt.auto.TtRtlLoginActivity::class.java))
                false
            }
        }
        pref(PREF_TT_RTL_PROFILE) {
            title = "RTL+-Profil"
            org.jellyfin.mobile.tt.auto.TtRtl.init(requireContext())
            summary = org.jellyfin.mobile.tt.auto.TtRtl.profileName?.let { "Aktuell: $it – tippen zum Wechseln" }
                ?: "Profil für Sender und Mediathek im Auto wählen (sonst das erste Profil des Kontos)."
            onClick {
                chooseRtlProfile()
                false
            }
        }
        pref(PREF_TT_RTL_LOGOUT) {
            title = "RTL+ abmelden"
            summary = "RTL+-Anmeldung aus der App entfernen (im Auto dann nur freie Sender wie ntv)."
            onClick {
                startActivity(
                    Intent(requireContext(), org.jellyfin.mobile.tt.auto.TtRtlLoginActivity::class.java)
                        .putExtra(org.jellyfin.mobile.tt.auto.TtRtlLoginActivity.EXTRA_LOGOUT, true),
                )
                false
            }
        }
        pref(PREF_TT_JOYN_LOGIN) {
            title = "Joyn-Anmeldung"
            summary = "Mit dem eigenen Joyn-Konto (auch PLUS+) anmelden (Login-Seite von Joyn) – dann laufen im Auto die Sender und " +
                "Inhalte des Kontos (Filme/Folgen bis 576p, live bis 720p)."
            onClick {
                startActivity(Intent(requireContext(), org.jellyfin.mobile.tt.auto.TtJoynLoginActivity::class.java))
                false
            }
        }
        pref(PREF_TT_JOYN_LOGOUT) {
            title = "Joyn abmelden"
            summary = "Joyn-Anmeldung aus der App entfernen (im Auto dann nur frei verfügbare Inhalte)."
            onClick {
                startActivity(
                    Intent(requireContext(), org.jellyfin.mobile.tt.auto.TtJoynLoginActivity::class.java)
                        .putExtra(org.jellyfin.mobile.tt.auto.TtJoynLoginActivity.EXTRA_LOGOUT, true),
                )
                false
            }
        }
        pref(PREF_TT_YOUTUBE_LOGIN) {
            title = "YouTube-Anmeldung"
            summary = "Einmal mit dem Google-Konto anmelden – dann sind YouTube-Abos, Verlauf und Premium auch im Auto da."
            onClick {
                startActivity(Intent(requireContext(), org.jellyfin.mobile.tt.auto.TtYouTubeLoginActivity::class.java))
                false
            }
        }
        pref(PREF_TT_PRIME_LOGIN) {
            title = "Prime Video-Anmeldung"
            summary = "Einmal mit dem Amazon-Konto anmelden – dann läuft Prime Video mit deinem Abo auch im Auto (im Stand). Hier kannst du auch gleich einen Film testen."
            onClick {
                startActivity(
                    Intent(requireContext(), org.jellyfin.mobile.tt.auto.TtYouTubeLoginActivity::class.java)
                        .putExtra(org.jellyfin.mobile.tt.auto.TtYouTubeLoginActivity.EXTRA_PRIME, true),
                )
                false
            }
        }
        pref(PREF_TT_DISNEY_LOGIN) {
            title = "Disney+-Anmeldung"
            summary = "Einmal mit dem Disney+-Konto anmelden – dann läuft Disney+ mit deinem Abo auch im Auto (im Stand). Hier kannst du auch gleich einen Film testen."
            onClick {
                startActivity(
                    Intent(requireContext(), org.jellyfin.mobile.tt.auto.TtYouTubeLoginActivity::class.java)
                        .putExtra(org.jellyfin.mobile.tt.auto.TtYouTubeLoginActivity.EXTRA_SITE, "DISNEY"),
                )
                false
            }
        }
        pref(PREF_TT_DISNEY_LOGOUT) {
            title = "Disney+ abmelden"
            summary = "Disney+-Anmeldung aus der App entfernen (YouTube und Prime Video bleiben angemeldet)."
            onClick {
                startActivity(
                    Intent(requireContext(), org.jellyfin.mobile.tt.auto.TtYouTubeLoginActivity::class.java)
                        .putExtra(org.jellyfin.mobile.tt.auto.TtYouTubeLoginActivity.EXTRA_SITE, "DISNEY")
                        .putExtra(org.jellyfin.mobile.tt.auto.TtYouTubeLoginActivity.EXTRA_LOGOUT, true),
                )
                false
            }
        }
        pref(PREF_TT_PRIME_LOGOUT) {
            title = "Prime Video abmelden"
            summary = "Amazon-Anmeldung aus der App entfernen (YouTube bleibt angemeldet)."
            onClick {
                startActivity(
                    Intent(requireContext(), org.jellyfin.mobile.tt.auto.TtYouTubeLoginActivity::class.java)
                        .putExtra(org.jellyfin.mobile.tt.auto.TtYouTubeLoginActivity.EXTRA_PRIME, true)
                        .putExtra(org.jellyfin.mobile.tt.auto.TtYouTubeLoginActivity.EXTRA_LOGOUT, true),
                )
                false
            }
        }
        pref(PREF_TT_YOUTUBE_LOGOUT) {
            title = "YouTube abmelden"
            summary = "Google-Anmeldung aus der App entfernen."
            onClick {
                startActivity(
                    Intent(requireContext(), org.jellyfin.mobile.tt.auto.TtYouTubeLoginActivity::class.java)
                        .putExtra(org.jellyfin.mobile.tt.auto.TtYouTubeLoginActivity.EXTRA_LOGOUT, true),
                )
                false
            }
        }
        categoryHeader(PREF_CATEGORY_MUSIC_PLAYER) {
            titleRes = R.string.pref_category_music_player
        }
        checkBox(Constants.PREF_MUSIC_NOTIFICATION_ALWAYS_DISMISSIBLE) {
            titleRes = R.string.pref_music_notification_always_dismissible_title
            summaryRes = R.string.pref_music_notification_always_dismissible_summary_off
            summaryOnRes = R.string.pref_music_notification_always_dismissible_summary_on
        }
        categoryHeader(PREF_CATEGORY_VIDEO_PLAYER) {
            titleRes = R.string.pref_category_video_player
        }
        val videoPlayerOptions = listOf(
            SelectionItem(VideoPlayerType.WEB_PLAYER, R.string.video_player_web, R.string.video_player_web_description),
            SelectionItem(
                VideoPlayerType.EXO_PLAYER,
                R.string.video_player_integrated,
                R.string.video_player_native_description,
            ),
            SelectionItem(
                VideoPlayerType.EXTERNAL_PLAYER,
                R.string.video_player_external,
                R.string.video_player_external_description,
            ),
        )
        singleChoice(Constants.PREF_VIDEO_PLAYER_TYPE, videoPlayerOptions) {
            titleRes = R.string.pref_video_player_type_title
            initialSelection = VideoPlayerType.WEB_PLAYER
            defaultOnSelectionChange { selection ->
                startLandscapeVideoInLandscapePreference.enabled = selection == VideoPlayerType.EXO_PLAYER
                swipeGesturesPreference.enabled = selection == VideoPlayerType.EXO_PLAYER
                rememberBrightnessPreference.enabled = selection == VideoPlayerType.EXO_PLAYER && swipeGesturesPreference.checked
                pressSpeedUpPreference.enabled = selection == VideoPlayerType.EXO_PLAYER
                backgroundAudioPreference.enabled = selection == VideoPlayerType.EXO_PLAYER
                horizontalGesturePreference.enabled = selection == VideoPlayerType.EXO_PLAYER
                directPlayAssPreference.enabled = selection == VideoPlayerType.EXO_PLAYER
                networkBufferPreference.enabled = selection == VideoPlayerType.EXO_PLAYER
                externalPlayerChoicePreference.enabled = selection == VideoPlayerType.EXTERNAL_PLAYER
            }
        }
        startLandscapeVideoInLandscapePreference = checkBox(Constants.PREF_EXOPLAYER_START_LANDSCAPE_VIDEO_IN_LANDSCAPE) {
            titleRes = R.string.pref_exoplayer_start_landscape_video_in_landscape
            enabled = appPreferences.videoPlayerType == VideoPlayerType.EXO_PLAYER
        }
        swipeGesturesPreference = checkBox(Constants.PREF_EXOPLAYER_ALLOW_SWIPE_GESTURES) {
            titleRes = R.string.pref_exoplayer_allow_brightness_volume_gesture
            enabled = appPreferences.videoPlayerType == VideoPlayerType.EXO_PLAYER
            defaultValue = true
            defaultOnCheckedChange { checked ->
                rememberBrightnessPreference.enabled = checked
            }
        }
        rememberBrightnessPreference = checkBox(Constants.PREF_EXOPLAYER_REMEMBER_BRIGHTNESS) {
            titleRes = R.string.pref_exoplayer_remember_brightness
            enabled = appPreferences.videoPlayerType == VideoPlayerType.EXO_PLAYER && appPreferences.exoPlayerAllowSwipeGestures
            defaultOnCheckedChange { checked ->
                if (!checked) appPreferences.exoPlayerBrightness = BRIGHTNESS_OVERRIDE_NONE
            }
        }
        pressSpeedUpPreference = checkBox(Constants.PREF_EXOPLAYER_ALLOW_PRESS_SPEED_UP) {
            titleRes = R.string.pref_exoplayer_allow_press_speed_up
            summaryRes = R.string.pref_exoplayer_allow_press_speed_up_summary
            enabled = appPreferences.videoPlayerType == VideoPlayerType.EXO_PLAYER
            defaultValue = true
        }
        backgroundAudioPreference = checkBox(Constants.PREF_EXOPLAYER_ALLOW_BACKGROUND_AUDIO) {
            titleRes = R.string.pref_exoplayer_allow_background_audio
            summaryRes = R.string.pref_exoplayer_allow_background_audio_summary
            enabled = appPreferences.videoPlayerType == VideoPlayerType.EXO_PLAYER
        }
        horizontalGesturePreference = checkBox(Constants.PREF_EXOPLAYER_ALLOW_HORIZONTAL_GESTURE) {
            titleRes = R.string.pref_exoplayer_allow_horizontal_gesture
            summaryRes = R.string.pref_exoplayer_allow_horizontal_gesture_summary
            enabled = appPreferences.videoPlayerType == VideoPlayerType.EXO_PLAYER
            defaultValue = true
        }
        directPlayAssPreference = checkBox(Constants.PREF_EXOPLAYER_DIRECT_PLAY_ASS) {
            titleRes = R.string.pref_exoplayer_direct_play_ass
            summaryRes = R.string.pref_exoplayer_direct_play_ass_summary
            enabled = appPreferences.videoPlayerType == VideoPlayerType.EXO_PLAYER
        }
        val networkBufferOptions = listOf(
            SelectionItem(
                Constants.NETWORK_BUFFER_AUTO,
                R.string.network_buffer_auto,
                R.string.network_buffer_auto_description,
            ),
            SelectionItem(
                Constants.NETWORK_BUFFER_LARGE,
                R.string.network_buffer_large,
                R.string.network_buffer_large_description,
            ),
            SelectionItem(
                Constants.NETWORK_BUFFER_EXTRA_LARGE,
                R.string.network_buffer_extra_large,
                R.string.network_buffer_extra_large_description,
            ),
        )
        networkBufferPreference = singleChoice(Constants.PREF_EXOPLAYER_NETWORK_BUFFER, networkBufferOptions) {
            titleRes = R.string.pref_exoplayer_network_buffer
            initialSelection = Constants.NETWORK_BUFFER_AUTO
            enabled = appPreferences.videoPlayerType == VideoPlayerType.EXO_PLAYER
        }

        // Generate available external player options
        val packageManager = requireContext().packageManager
        val externalPlayerOptions = listOf(
            SelectionItem(
                ExternalPlayerPackage.SYSTEM_DEFAULT,
                R.string.external_player_system_default,
                R.string.external_player_system_default_description,
            ),
            SelectionItem(
                ExternalPlayerPackage.MPV_PLAYER,
                R.string.external_player_mpv,
                R.string.external_player_mpv_description,
            ),
            SelectionItem(
                ExternalPlayerPackage.MX_PLAYER_FREE,
                R.string.external_player_mx_player_free,
                R.string.external_player_mx_player_free_description,
            ),
            SelectionItem(
                ExternalPlayerPackage.MX_PLAYER_PRO,
                R.string.external_player_mx_player_pro,
                R.string.external_player_mx_player_pro_description,
            ),
            SelectionItem(
                ExternalPlayerPackage.VLC_PLAYER,
                R.string.external_player_vlc_player,
                R.string.external_player_vlc_player_description,
            ),
            SelectionItem(
                ExternalPlayerPackage.MPVKT_PLAYER,
                R.string.external_player_mpvkt,
                R.string.external_player_mpvkt_description,
            ),
        ).filter { item ->
            item.key == ExternalPlayerPackage.SYSTEM_DEFAULT || packageManager.isPackageInstalled(item.key)
        }

        // Revert if current selection isn't available
        if (!packageManager.isPackageInstalled(appPreferences.externalPlayerApp)) {
            appPreferences.externalPlayerApp = ExternalPlayerPackage.SYSTEM_DEFAULT
        }

        externalPlayerChoicePreference = singleChoice(Constants.PREF_EXTERNAL_PLAYER_APP, externalPlayerOptions) {
            titleRes = R.string.external_player_app
            enabled = appPreferences.videoPlayerType == VideoPlayerType.EXTERNAL_PLAYER
        }
        val subtitleSettingsIntent = Intent(Settings.ACTION_CAPTIONING_SETTINGS)
        if (subtitleSettingsIntent.resolveActivity(requireContext().packageManager) != null) {
            pref(Constants.PREF_SUBTITLE_STYLE) {
                titleRes = R.string.pref_subtitle_style
                summaryRes = R.string.pref_subtitle_style_summary
                defaultOnClick {
                    startActivity(subtitleSettingsIntent)
                }
            }
        }
        categoryHeader(PREF_CATEGORY_DOWNLOADS) {
            titleRes = R.string.pref_category_downloads
        }

        val downloadMethods = listOf(
            SelectionItem(
                DownloadMethod.WIFI_ONLY.intValue,
                R.string.wifi_only,
                R.string.wifi_only_summary,
            ),
            SelectionItem(
                DownloadMethod.MOBILE_DATA.intValue,
                R.string.mobile_data,
                R.string.mobile_data_summary,
            ),
            SelectionItem(
                DownloadMethod.MOBILE_AND_ROAMING.intValue,
                R.string.mobile_data_and_roaming,
                R.string.mobile_data_and_roaming_summary,
            ),
        )
        singleChoice(Constants.PREF_DOWNLOAD_METHOD, downloadMethods) {
            titleRes = R.string.network_title
            initialSelection = DownloadMethod.DEFAULT.intValue
        }

        downloadLocationPreference = pref(Constants.PREF_STORAGE_LOCATION) {
            val location = storageManager.getStorageLocation()

            titleRes = R.string.pref_download_location
            summary = location?.name ?: getString(R.string.menu_item_none)

            onClick {
                storageLocationPicker.launch(location?.uri ?: storageManager.defaultStorageLocation)
                false
            }
        }
    }

    /** RTL+-Profile des Kontos holen und eines wählen (gilt im Auto für Sender und Mediathek). */
    private fun chooseRtlProfile() {
        val rtl = org.jellyfin.mobile.tt.auto.TtRtl
        val context = requireContext()
        rtl.init(context)
        if (!rtl.loggedIn) {
            android.widget.Toast.makeText(context, "Zuerst bei RTL+ anmelden", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val profiles = runCatching { rtl.profiles() }.getOrNull().orEmpty()
            if (profiles.isEmpty()) {
                android.widget.Toast.makeText(context, "RTL+-Profile gerade nicht abrufbar", android.widget.Toast.LENGTH_LONG).show()
                return@launch
            }
            val current = rtl.profileName
            android.app.AlertDialog.Builder(context)
                .setTitle("RTL+-Profil")
                .setSingleChoiceItems(profiles.map { it.first }.toTypedArray(), profiles.indexOfFirst { it.first == current }) { dialog, which ->
                    val (name, uid) = profiles[which]
                    viewLifecycleOwner.lifecycleScope.launch {
                        rtl.setProfile(uid, name)
                        android.widget.Toast.makeText(context, "RTL+-Profil: $name", android.widget.Toast.LENGTH_SHORT).show()
                    }
                    dialog.dismiss()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    companion object {
        const val PREF_CATEGORY_MUSIC_PLAYER = "pref_category_music"
        const val PREF_CATEGORY_VIDEO_PLAYER = "pref_category_video"
        const val PREF_CATEGORY_DOWNLOADS = "pref_category_downloads"
        const val PREF_CATEGORY_ANDROID_AUTO = "pref_category_tt_android_auto"
        const val PREF_TT_YOUTUBE_LOGIN = "pref_tt_youtube_login"
        const val PREF_TT_PRIME_LOGIN = "pref_tt_prime_login"
        const val PREF_TT_TILE_ORDER = "pref_tt_tile_order"
        const val PREF_TT_PRIME_LOGOUT = "pref_tt_prime_logout"
        const val PREF_TT_DISNEY_LOGIN = "pref_tt_disney_login"
        const val PREF_TT_DISNEY_LOGOUT = "pref_tt_disney_logout"
        const val PREF_TT_RTL_LOGIN = "pref_tt_rtl_login"
        const val PREF_TT_RTL_LOGOUT = "pref_tt_rtl_logout"
        const val PREF_TT_RTL_PROFILE = "pref_tt_rtl_profile"
        const val PREF_TT_JOYN_LOGIN = "pref_tt_joyn_login"
        const val PREF_TT_JOYN_LOGOUT = "pref_tt_joyn_logout"
        const val PREF_TT_M3U_LISTS = "pref_tt_m3u_lists"
        const val PREF_TT_YOUTUBE_LOGOUT = "pref_tt_youtube_logout"
        const val PREF_TT_INSTALL = "pref_tt_install"
        const val PREF_TT_UPDATE = "pref_tt_update"
        const val PREF_TT_FAVORITES = "pref_tt_favorites"
        const val PREF_TT_EXPORT = "pref_tt_export"
        const val PREF_TT_IMPORT = "pref_tt_import"
    }
}
