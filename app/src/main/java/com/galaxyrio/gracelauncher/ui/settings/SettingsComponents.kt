@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.galaxyrio.gracelauncher.ui.settings

import com.galaxyrio.gracelauncher.ui.theme.WithoutFontShadow
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.galaxyrio.gracelauncher.R

internal data class SettingsStorageState(val loading: Boolean = false, val loadFailed: Boolean = false, val saveFailed: Boolean = false) {
    val canEdit: Boolean get() = !loading && !loadFailed
}

internal val LocalSettingsStorageState = staticCompositionLocalOf { SettingsStorageState() }

/** The current navigation entry owns the guarded route to shared font colors. */
internal val LocalOpenFontColors = staticCompositionLocalOf<(() -> Unit)?> { null }
internal val LocalOpenDigitalWellbeing = staticCompositionLocalOf<(() -> Unit)?> { null }

/** Scrollable content includes this inset; fixed bottom controls stay above it. */
internal val LocalSettingsBottomInset = staticCompositionLocalOf { 0.dp }
private val LocalSettingsHeaderButtonSize = staticCompositionLocalOf { 48.dp }

@Composable
internal fun SettingsAppearanceAction(label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.testTag("settings_appearance")) {
        Icon(painterResource(R.drawable.ms_palette), label)
    }
}

@Composable
internal fun SettingsScaffold(
    title: String,
    tag: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    fixedCollapsed: Boolean = false,
    wallpaperBackground: Boolean = false,
    wallpaperNavigationBar: Boolean = false,
    controlsAbovePreview: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) = WithoutFontShadow {
    val reportSystemBarBackground = LocalSettingsSystemBarBackground.current
    SideEffect {
        reportSystemBarBackground(when {
            !wallpaperBackground -> SettingsSystemBarBackground.Surface
            controlsAbovePreview -> SettingsSystemBarBackground.WallpaperWithTopScrim
            wallpaperNavigationBar -> SettingsSystemBarBackground.Wallpaper
            else -> SettingsSystemBarBackground.WallpaperWithBottomScrim
        })
    }
    val collapsedOffset = with(LocalDensity.current) {
        (TopAppBarDefaults.LargeAppBarCollapsedHeight -
            TopAppBarDefaults.LargeFlexibleAppBarWithoutSubtitleExpandedHeight).toPx()
    }
    val scrollBehavior = if (fixedCollapsed) {
        TopAppBarDefaults.pinnedScrollBehavior(
            state = rememberTopAppBarState(
                initialHeightOffsetLimit = collapsedOffset,
                initialHeightOffset = collapsedOffset,
            ),
            canScroll = { false },
        )
    } else {
        TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    }
    // Keep the same flexible bar, including its typography and insets. Pin its
    // collapsed state even when font scaling changes the measured height limit.
    LaunchedEffect(fixedCollapsed, scrollBehavior.state.heightOffsetLimit) {
        if (fixedCollapsed) scrollBehavior.state.heightOffset = scrollBehavior.state.heightOffsetLimit
    }
    val storage = LocalSettingsStorageState.current
    val containerColor = if (wallpaperBackground) Color.Transparent else MaterialTheme.colorScheme.surfaceContainer
    val wallpaperHeaderColor = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = SettingsPreviewSurfaceAlpha)
    val appBarColor = if (wallpaperBackground && controlsAbovePreview) wallpaperHeaderColor else containerColor
    val backButtonColor = if (wallpaperBackground) wallpaperHeaderColor
        else MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = SettingsPreviewSurfaceAlpha)
    val titleHeight = rememberTextMeasurer().measure(title, style = MaterialTheme.typography.titleLarge, maxLines = 1).size.height
    val headerButtonSize = (with(LocalDensity.current) { titleHeight.toDp() } + 16.dp).coerceAtLeast(48.dp)
    Scaffold(
        modifier = modifier.fillMaxSize().testTag(tag).then(
            if (fixedCollapsed) Modifier else Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        ),
        containerColor = containerColor,
        // Transparent wallpaper pages cannot infer an on-color from their container.
        contentColor = MaterialTheme.colorScheme.onSurface,
        topBar = {
            LargeFlexibleTopAppBar(
                title = {
                    if (wallpaperBackground) Surface(
                        modifier = Modifier.padding(start = 4.dp).height(headerButtonSize),
                        shape = CircleShape,
                        color = wallpaperHeaderColor,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ) {
                        Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
                            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    } else {
                        // Match the capsule's text inset when collapsed, retaining the expanded title's original margin.
                        Text(title, Modifier.padding(start = 4.dp + 16.dp * scrollBehavior.state.collapsedFraction))
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("settings_back")
                        // Material's navigation slot already adds 4dp at the safe start edge.
                        .padding(start = 12.dp).size(headerButtonSize).background(backButtonColor, CircleShape)) {
                        Icon(painterResource(R.drawable.ms_arrow_back), stringResource(R.string.settings_back),
                            tint = MaterialTheme.colorScheme.onSurface)
                    }
                },
                actions = {
                    CompositionLocalProvider(LocalSettingsHeaderButtonSize provides headerButtonSize) { actions() }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = appBarColor,
                    scrolledContainerColor = appBarColor,
                ),
                scrollBehavior = scrollBehavior,
            )
        },
        bottomBar = {
            val message = when {
                storage.loading -> R.string.settings_storage_loading
                storage.loadFailed -> R.string.settings_storage_load_error
                storage.saveFailed -> R.string.settings_storage_save_error
                else -> null
            }
            if (message != null) Surface(
                modifier = Modifier.fillMaxWidth(),
                color = if (storage.loading) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.errorContainer,
                contentColor = if (storage.loading) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onErrorContainer,
            ) {
                Text(stringResource(message), Modifier.navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp).testTag("settings_storage_status"), style = MaterialTheme.typography.bodyMedium)
            }
        },
        content = { padding ->
            val direction = LocalLayoutDirection.current
            val navigationBottom = minOf(padding.calculateBottomPadding(),
                WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())
            val fixedBottom = padding.calculateBottomPadding() - navigationBottom
            val viewportPadding = PaddingValues(
                start = padding.calculateStartPadding(direction), top = padding.calculateTopPadding(),
                end = padding.calculateEndPadding(direction), bottom = fixedBottom,
            )
            // Let lists draw beneath the transparent navigation bar. Keep its safe
            // area inside scrollable content, without duplicating it above the IME.
            val imeOverlap = (WindowInsets.ime.asPaddingValues().calculateBottomPadding() - fixedBottom).coerceAtLeast(0.dp)
            CompositionLocalProvider(LocalSettingsBottomInset provides (navigationBottom - imeOverlap).coerceAtLeast(0.dp)) {
                content(viewportPadding)
            }
        },
    )
}

@Composable
internal fun SettingsApplyAction(
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    FilledIconButton(
        onClick = onClick, enabled = enabled,
        modifier = modifier.padding(end = 12.dp).size(LocalSettingsHeaderButtonSize.current),
        shape = CircleShape,
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = MaterialTheme.colorScheme.primary.copy(alpha = SettingsPreviewSurfaceAlpha),
            contentColor = MaterialTheme.colorScheme.onPrimary,
        ),
    ) {
        Icon(painterResource(R.drawable.ms_check), contentDescription, Modifier.size(24.dp))
    }
}

@Composable
internal fun SettingsAppBarAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    TextButton(onClick = onClick, modifier = modifier, enabled = enabled) {
        Text(text, style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
internal fun SettingsList(padding: PaddingValues, content: LazyListScope.() -> Unit) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding().padding(horizontal = 16.dp).testTag("settings_list"),
        contentPadding = PaddingValues(bottom = 24.dp + LocalSettingsBottomInset.current),
        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        content = content,
    )
}

/** Shortcuts use the same destination and back stack as entries in the settings directory. */
internal fun LazyListScope.relatedSettings(
    navigate: (SettingsPage) -> Unit,
    vararg links: Pair<SettingsPage, Int>,
) {
    if (links.isEmpty()) return
    item("related_heading") { SettingsHeading(stringResource(R.string.settings_related)) }
    item("related_settings") {
        Surface(
            modifier = Modifier.fillMaxWidth().testTag("related_settings"),
            shape = ListItemDefaults.segmentedShapes(0, 1).shape,
            color = MaterialTheme.colorScheme.surfaceBright,
            contentColor = MaterialTheme.colorScheme.primary,
        ) {
            Column {
                val enabled = LocalSettingsStorageState.current.canEdit
                links.forEach { (page, title) ->
                    Box(
                        modifier = Modifier.fillMaxWidth().testTag("related_${page.name.lowercase()}")
                            .clickable(enabled = enabled, role = Role.Button) { navigate(page) }
                            .heightIn(min = 40.dp).padding(horizontal = 16.dp, vertical = 6.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(stringResource(title), style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Normal)
                    }
                }
            }
        }
    }
}

internal fun LazyListScope.animatedSettingsItem(key: String, content: @Composable () -> Unit) {
    item(key = key) {
        Box(Modifier.animateItem(fadeInSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
            fadeOutSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
            placementSpec = MaterialTheme.motionScheme.defaultSpatialSpec())) { content() }
    }
}

@Composable
internal fun connectedShapes(index: Int, count: Int) = when (index) {
    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
    count - 1 -> ButtonGroupDefaults.connectedTrailingButtonShapes()
    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
}

@Composable
internal fun SettingsHeading(text: String) {
    Text(
        text,
        modifier = Modifier.padding(start = 4.dp, top = 24.dp, bottom = 8.dp),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
    )
}

/** Shared feature master switch; ordinary settings below remain segmented rows. */
@Composable
internal fun SettingsFeatureBanner(
    title: String,
    checked: Boolean,
    tag: String,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    val editable = enabled && LocalSettingsStorageState.current.canEdit
    Column(Modifier.padding(vertical = 24.dp)) {
        Surface(
            checked = checked,
            onCheckedChange = { value -> if (editable) onCheckedChange(value) },
            enabled = editable,
            modifier = Modifier.fillMaxWidth().testTag(tag), shape = CircleShape,
            color = if (checked) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceBright,
            contentColor = if (checked) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
        ) {
            Row(Modifier.heightIn(min = 72.dp).padding(horizontal = 24.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.width(16.dp))
                Switch(checked, null, enabled = editable)
            }
        }
    }
}

@Composable
internal fun SettingsActionItem(
    title: String,
    summary: String?,
    index: Int,
    count: Int,
    tag: String,
    enabled: Boolean = true,
    leading: @Composable (() -> Unit)? = null,
    trailing: @Composable (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    SegmentedListItem(
        onClick = onClick,
        enabled = enabled && LocalSettingsStorageState.current.canEdit,
        modifier = modifier.testTag(tag),
        shapes = ListItemDefaults.segmentedShapes(index = index, count = count),
        colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceBright),
        leadingContent = leading,
        content = { Text(title) },
        supportingContent = if (summary == null) null else ({ Text(summary) }),
        trailingContent = trailing,
    )
}

@Composable
internal fun SettingsToggleItem(
    title: String,
    summary: String?,
    checked: Boolean,
    index: Int,
    count: Int,
    tag: String,
    enabled: Boolean = true,
    leading: @Composable (() -> Unit)? = null,
    containerColor: Color = MaterialTheme.colorScheme.surfaceBright,
    defaultChecked: Boolean? = null,
    onCheckedChange: (Boolean) -> Unit,
) {
    val shapes = ListItemDefaults.segmentedShapes(index = index, count = count)
    val colors = ListItemDefaults.segmentedColors(containerColor = containerColor)
    SegmentedListItem(
        checked = checked,
        onCheckedChange = onCheckedChange,
        enabled = enabled && LocalSettingsStorageState.current.canEdit,
        modifier = Modifier.testTag(tag),
        // A preference toggle is not a selected list item. Keep the group's
        // outline and colors stable; only the switch reflects the saved value.
        shapes = shapes.copy(
            selectedShape = shapes.shape, pressedShape = shapes.shape,
            focusedShape = shapes.shape, hoveredShape = shapes.shape, draggedShape = shapes.shape,
        ),
        colors = colors.copy(
            selectedContainerColor = colors.containerColor,
            selectedContentColor = colors.contentColor,
            selectedLeadingContentColor = colors.leadingContentColor,
            selectedTrailingContentColor = colors.trailingContentColor,
            selectedOverlineContentColor = colors.overlineContentColor,
            selectedSupportingContentColor = colors.supportingContentColor,
        ),
        leadingContent = leading,
        content = { Text(title) },
        supportingContent = if (summary == null) null else ({ Text(summary) }),
        // The whole segmented item is the sole toggle and accessibility target.
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (defaultChecked != null) ResetIconButton(title,
                    enabled && LocalSettingsStorageState.current.canEdit && defaultChecked != checked, "${tag}_reset") {
                    onCheckedChange(defaultChecked)
                }
                Switch(
                    checked = checked, onCheckedChange = null,
                    enabled = enabled && LocalSettingsStorageState.current.canEdit,
                    modifier = Modifier.testTag("${tag}_switch"),
                )
            }
        },
    )
}
