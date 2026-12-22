package com.galaxyrio.gracelauncher.ui.settings

import androidx.annotation.StringRes
import com.galaxyrio.gracelauncher.R
import com.galaxyrio.gracelauncher.ui.components.LauncherSymbol

internal enum class SettingsPage {
    Root,
    HomeScreen, Homepage, AppListSettings, AppList, ListAppearance, Alphabet,
    WidgetScreen, WidgetScreenEditor, FeedScreen, StatusScreen, TabletsFoldables, Screens,

    Glance, GlancePresets, ClockStyle, GlanceColors, Clock,
    Calendar, CalendarSources, CalendarApp, TasksOrg, TaskLists, Weather, WeatherApp, AgendaAppearance,
    MediaPlayer, MediaPlayerApp, MediaPlayerAppearance,
    Search, SearchScope, ShortcutSearch, SearchAppearance,
    GraceButton, GraceButtonAppearance, GraceButtonPosition, GraceAction, GraceApp, GraceShortcut, GraceFolder,
    ShortcutsFolders, PopupNotifications, NotificationAppearance, ListPopupGestures, InsidePopupGestures,

    AppCategories, CategoryEditor, Groups, Folders, FolderEditor, AppStacks, AppStackAppearance, AppStackGestures,
    WidgetStacks, HiddenApps, Profiles, PrivateSpace, PrivateSpaceEditor, WorkProfile, WorkProfileEditor,

    Themes, Wallpaper, WallpaperDesigner, IconsFonts, IconPacks, IconDesigner, IconDesignerApp,
    Fonts, FontColors, FontShadow, Gestures, GestureNavigation, DeviceSpecific, DigitalWellbeing,
    Advanced, LabGraceButton, LabGesture, LabPopup, LabAccessibility, LabDismiss,
    Backup, Language, About, Changelog, Licenses, AppLicense,
}

/** Section titles organize the directory without introducing extra navigation destinations. */
internal data class SettingsSection(@StringRes val title: Int, val entries: List<SettingsEntry>)

internal data class SettingsEntry(
    val page: SettingsPage,
    @StringRes val title: Int,
    val icon: LauncherSymbol,
    @StringRes val summary: Int? = null,
)

internal fun settingsDirectory(showLanguage: Boolean): List<SettingsSection> = listOf(
    SettingsSection(R.string.settings_pages_layout, listOf(
        SettingsEntry(SettingsPage.HomeScreen, R.string.settings_home_screen, LauncherSymbol.Home),
        SettingsEntry(SettingsPage.AppListSettings, R.string.settings_folder_app_list, LauncherSymbol.Apps),
        SettingsEntry(SettingsPage.WidgetScreen, R.string.widget_screen_title, LauncherSymbol.Widgets),
        SettingsEntry(SettingsPage.FeedScreen, R.string.settings_feed_screen, LauncherSymbol.Category, R.string.settings_coming_soon),
        SettingsEntry(SettingsPage.StatusScreen, R.string.settings_status_screen, LauncherSymbol.Notifications, R.string.settings_coming_soon),
        SettingsEntry(SettingsPage.TabletsFoldables, R.string.settings_tablets_foldables, LauncherSymbol.SplitscreenLandscape),
    )),
    SettingsSection(R.string.settings_desktop_components, listOf(
        SettingsEntry(SettingsPage.Glance, R.string.settings_glance, LauncherSymbol.Clock, R.string.settings_glance_description),
        SettingsEntry(SettingsPage.AgendaAppearance, R.string.settings_agenda_panel, LauncherSymbol.Calendar, R.string.settings_agenda_panel_description),
        SettingsEntry(SettingsPage.MediaPlayer, R.string.settings_media_player, LauncherSymbol.Music),
        SettingsEntry(SettingsPage.Search, R.string.settings_search, LauncherSymbol.Search),
        SettingsEntry(SettingsPage.GraceButton, R.string.settings_grace_button, LauncherSymbol.Star, R.string.settings_grace_button_summary),
        SettingsEntry(SettingsPage.ShortcutsFolders, R.string.popups_title, LauncherSymbol.Outbound, R.string.settings_popup_description),
    )),
    SettingsSection(R.string.settings_app_organization, listOf(
        SettingsEntry(SettingsPage.AppCategories, R.string.app_categories_title, LauncherSymbol.Category),
        SettingsEntry(SettingsPage.Groups, R.string.settings_groups, LauncherSymbol.Folder),
        SettingsEntry(SettingsPage.WidgetStacks, R.string.widget_stacks_title, LauncherSymbol.Steppers),
        SettingsEntry(SettingsPage.HiddenApps, R.string.settings_hide_apps, LauncherSymbol.VisibilityOff),
        SettingsEntry(SettingsPage.Profiles, R.string.settings_profiles, LauncherSymbol.Lock),
    )),
    SettingsSection(R.string.settings_global, listOf(
        SettingsEntry(SettingsPage.Themes, R.string.settings_theme_wallpaper, LauncherSymbol.Palette),
        SettingsEntry(SettingsPage.IconsFonts, R.string.settings_icons_fonts, LauncherSymbol.DesignServices),
        SettingsEntry(SettingsPage.Gestures, R.string.settings_gestures_haptics, LauncherSymbol.Gesture),
        SettingsEntry(SettingsPage.DeviceSpecific, R.string.settings_device_specific, LauncherSymbol.Gesture, R.string.settings_device_specific_summary),
        SettingsEntry(SettingsPage.DigitalWellbeing, R.string.digital_wellbeing, LauncherSymbol.Hourglass),
    )),
    SettingsSection(R.string.settings_misc, buildList {
        add(SettingsEntry(SettingsPage.Advanced, R.string.settings_advanced, LauncherSymbol.Settings, R.string.settings_advanced_description))
        add(SettingsEntry(SettingsPage.Backup, R.string.settings_backup, LauncherSymbol.Cloud))
        if (showLanguage) add(SettingsEntry(SettingsPage.Language, R.string.settings_language, LauncherSymbol.Language))
        add(SettingsEntry(SettingsPage.About, R.string.settings_about, LauncherSymbol.Info))
    }),
)
