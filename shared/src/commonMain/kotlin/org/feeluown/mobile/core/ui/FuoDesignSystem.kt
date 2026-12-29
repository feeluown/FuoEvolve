package org.feeluown.mobile

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SearchBar
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

/** Common spacing is shared by screen gutters, groups and component padding. */
internal object FuoSpacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
}

/** Motion entry point; fixed durations are compatibility tokens for existing transitions only. */
internal object FuoMotion {
    const val pageTransitionMillis = 300
    const val pageFadeMillis = 180
    const val coverTransitionMillis = 360
    const val coverFadeMillis = 220
    const val themeColorTransitionMillis = 420
    const val progressAnimationMillis = 180
    const val overlayEnterMillis = 240
    const val overlayExitMillis = 200
    const val overlayFadeMillis = 160

    const val surfacePressedScale = 0.985f
    const val prominentPressedScale = 0.975f

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    fun <T> fastSpatialSpec(): FiniteAnimationSpec<T> = MaterialTheme.motionScheme.fastSpatialSpec()

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    fun <T> defaultSpatialSpec(): FiniteAnimationSpec<T> = MaterialTheme.motionScheme.defaultSpatialSpec()

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    fun <T> slowSpatialSpec(): FiniteAnimationSpec<T> = MaterialTheme.motionScheme.slowSpatialSpec()

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    fun <T> fastEffectsSpec(): FiniteAnimationSpec<T> = MaterialTheme.motionScheme.fastEffectsSpec()

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    fun <T> defaultEffectsSpec(): FiniteAnimationSpec<T> = MaterialTheme.motionScheme.defaultEffectsSpec()

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    fun <T> slowEffectsSpec(): FiniteAnimationSpec<T> = MaterialTheme.motionScheme.slowEffectsSpec()
}

internal object FuoMediaOverlay {
    val background = Color.Black
    val scrim = Color.Black.copy(alpha = 0.6f)
}

internal val FuoMinimumTouchTarget = 48.dp

internal fun Modifier.fuoInteractive(): Modifier = sizeIn(
    minWidth = FuoMinimumTouchTarget,
    minHeight = FuoMinimumTouchTarget,
)

@Composable
internal fun Modifier.fuoPressFeedback(
    interactionSource: MutableInteractionSource,
    enabled: Boolean = true,
    pressedScale: Float = FuoMotion.surfacePressedScale,
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (enabled && pressed) pressedScale else 1f,
        animationSpec = FuoMotion.fastSpatialSpec(),
        label = "Fuo press feedback",
    )
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

@Composable
internal fun FuoSectionCard(
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val interactiveModifier = if (onClick == null) {
        modifier
    } else {
        modifier
            .fuoInteractive()
            .fuoPressFeedback(interactionSource = interactionSource, enabled = enabled)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
    }
    Surface(
        modifier = interactiveModifier,
        color = if (onClick == null) fuoSectionColor() else fuoInteractiveColor(),
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = FuoVisualTokens.group,
        tonalElevation = FuoElevation.content,
    ) {
        Column(
            modifier = Modifier.padding(FuoSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(FuoSpacing.md),
            content = content,
        )
    }
}

@Composable
internal fun FuoListItem(
    headlineContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    supportingContent: (@Composable () -> Unit)? = null,
    leadingContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val itemModifier = if (onClick == null) {
        modifier
    } else {
        modifier
            .fuoPressFeedback(interactionSource = interactionSource, enabled = enabled)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
    }
    ListItem(
        headlineContent = headlineContent,
        modifier = if (onClick == null) itemModifier else itemModifier.fuoInteractive(),
        supportingContent = supportingContent,
        leadingContent = leadingContent,
        trailingContent = trailingContent,
        colors = if (selected) {
            ListItemDefaults.colors(
                containerColor = FuoSurfaceColors.selected(MaterialTheme.colorScheme),
                headlineColor = MaterialTheme.colorScheme.onSecondaryContainer,
                supportingColor = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        } else {
            ListItemDefaults.colors(containerColor = Color.Transparent)
        },
    )
}

@Composable
internal fun FuoSettingRow(
    title: String,
    modifier: Modifier = Modifier,
    supportingText: String? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    leadingContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
) {
    FuoListItem(
        modifier = modifier,
        enabled = enabled,
        onClick = onClick,
        leadingContent = leadingContent,
        trailingContent = trailingContent,
        headlineContent = { Text(title) },
        supportingContent = supportingText?.let { description ->
            { Text(description, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        },
    )
}

@Composable
internal fun FuoMetadataChip(
    label: String,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
    onClick: (() -> Unit)? = null,
) {
    val chipModifier = modifier.height(AssistChipDefaults.Height)
    val chipColors = AssistChipDefaults.assistChipColors()
    val chipBorder = AssistChipDefaults.assistChipBorder(enabled = true)
    if (onClick != null) {
        AssistChip(
            modifier = chipModifier,
            onClick = onClick,
            label = { Text(label, maxLines = 1) },
            leadingIcon = leadingIcon?.let { image ->
                { Icon(image, contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize)) }
            },
            shape = AssistChipDefaults.shape,
            colors = chipColors,
            border = chipBorder,
        )
    } else {
        Surface(
            modifier = chipModifier,
            color = chipColors.containerColor,
            contentColor = chipColors.labelColor,
            shape = AssistChipDefaults.shape,
            border = chipBorder,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = FuoSpacing.sm),
                horizontalArrangement = Arrangement.spacedBy(FuoSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                leadingIcon?.let {
                    Icon(
                        it,
                        contentDescription = null,
                        tint = chipColors.leadingIconContentColor,
                        modifier = Modifier.size(AssistChipDefaults.IconSize),
                    )
                }
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    color = chipColors.labelColor,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
internal fun FuoEmptyState(
    title: String,
    modifier: Modifier = Modifier,
    supportingText: String? = null,
    icon: ImageVector? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Surface(
        modifier = modifier,
        color = fuoSectionColor(),
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = FuoVisualTokens.group,
        tonalElevation = FuoElevation.content,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(FuoSpacing.xl),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(FuoSpacing.sm),
        ) {
            icon?.let {
                Icon(it, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            }
            Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            supportingText?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            if (actionLabel != null && onAction != null) {
                Button(onClick = onAction) { Text(actionLabel) }
            }
        }
    }
}

@Composable
internal fun FuoIconButton(
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    IconButton(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interactionSource,
        modifier = modifier
            .fuoInteractive()
            .fuoPressFeedback(interactionSource = interactionSource, enabled = enabled)
            .semantics {
                this.contentDescription = contentDescription
                role = Role.Button
            },
        content = content,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FuoSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    placeholder: String = "歌曲、歌手或专辑",
    onClear: (() -> Unit)? = null,
    clearContentDescription: String = "清空搜索",
    trailingContent: (@Composable () -> Unit)? = null,
) {
    val clearFadeSpec = FuoMotion.fastEffectsSpec<Float>()
    val clearSpatialSpec = FuoMotion.fastSpatialSpec<IntSize>()
    val resolvedTrailing: (@Composable () -> Unit)? = if (onClear != null || trailingContent != null) {
        {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onClear != null) {
                    AnimatedVisibility(
                        visible = query.isNotEmpty(),
                        enter = fadeIn(clearFadeSpec) + expandHorizontally(clearSpatialSpec),
                        exit = fadeOut(clearFadeSpec) + shrinkHorizontally(clearSpatialSpec),
                    ) {
                        FuoIconButton(
                            contentDescription = clearContentDescription,
                            enabled = enabled,
                            onClick = onClear,
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = null)
                        }
                    }
                }
                trailingContent?.invoke()
            }
        }
    } else {
        null
    }
    SearchBar(
        inputField = {
            SearchBarDefaults.InputField(
                query = query,
                onQueryChange = onQueryChange,
                onSearch = { onSearch() },
                expanded = false,
                onExpandedChange = {},
                enabled = enabled,
                placeholder = { Text(placeholder) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = resolvedTrailing,
            )
        },
        expanded = false,
        onExpandedChange = {},
        modifier = modifier,
        content = {},
    )
}

internal fun standardContentPadding(): PaddingValues = PaddingValues(
    horizontal = FuoSpacing.lg,
    vertical = FuoSpacing.md,
)
