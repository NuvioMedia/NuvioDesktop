package com.nuvio.app.features.following

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioAsyncImage
import com.nuvio.app.core.ui.NuvioShelfSection
import com.nuvio.app.features.details.PersonDetail
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.components.HomePosterCard
import com.nuvio.app.features.home.stableKey
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.following_follow
import nuvio.composeapp.generated.resources.following_following
import nuvio.composeapp.generated.resources.following_home_title
import nuvio.composeapp.generated.resources.following_unfollow
import org.jetbrains.compose.resources.stringResource

/** Follow / Following on a person's page. Following puts their new titles on Home and them in Library. */
@Composable
fun FollowPersonButton(person: PersonDetail, modifier: Modifier = Modifier) {
    val follows by remember { FollowingRepository.ensureLoaded(); FollowingRepository.follows }
        .collectAsStateWithLifecycle()
    val following = FollowingRepository.isFollowing(follows, person.tmdbId)
    val onClick = { FollowingRepository.setFollowing(person, !following) }
    val contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp)
    if (following) {
        FilledTonalButton(onClick = onClick, modifier = modifier, contentPadding = contentPadding) {
            Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(stringResource(Res.string.following_following))
        }
    } else {
        Button(onClick = onClick, modifier = modifier, contentPadding = contentPadding) {
            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(stringResource(Res.string.following_follow))
        }
    }
}

/** Home's "New from people you follow": shown once you follow someone with a title from the last year. */
@Composable
fun HomeFollowingRow(
    sectionPadding: Dp,
    onPosterClick: ((MetaPreview) -> Unit)?,
    onPosterLongClick: ((MetaPreview) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val follows by remember { FollowingRepository.ensureLoaded(); FollowingRepository.follows }
        .collectAsStateWithLifecycle()
    val titles by FollowingRepository.newTitles.collectAsStateWithLifecycle()
    val followKey = follows.joinToString(",") { it.tmdbId.toString() }
    LaunchedEffect(followKey) { FollowingRepository.refreshNewTitles() }
    if (follows.isEmpty() || titles.isEmpty()) return
    NuvioShelfSection(
        title = stringResource(Res.string.following_home_title),
        entries = titles,
        modifier = modifier,
        headerHorizontalPadding = sectionPadding,
        rowContentPadding = PaddingValues(horizontal = sectionPadding),
        key = { it.stableKey() },
    ) { item ->
        HomePosterCard(
            item = item,
            onClick = onPosterClick?.let { { it(item) } },
            onLongClick = onPosterLongClick?.let { { it(item) } },
        )
    }
}

/** Library › Following: who you follow, newest first. A card opens their page; its ✓ stops following them. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FollowingPeopleGrid(
    follows: List<FollowedPerson>,
    onPersonClick: ((FollowedPerson) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        follows.forEach { person ->
            key(person.tmdbId) {
                FollowedPersonCard(person = person, onClick = onPersonClick?.let { { it(person) } })
            }
        }
    }
}

@Composable
private fun FollowedPersonCard(person: FollowedPerson, onClick: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .width(148.dp)
            .clip(RoundedCornerShape(16.dp))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(contentAlignment = Alignment.BottomEnd) {
            Box(
                modifier = Modifier
                    .size(124.dp)
                    .clip(CircleShape)
                    .background(colors.surfaceVariant)
                    .border(1.dp, colors.outline.copy(alpha = 0.40f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (!person.photo.isNullOrBlank()) {
                    NuvioAsyncImage(
                        model = person.photo,
                        contentDescription = person.name,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    Text(
                        text = person.name.split(' ').mapNotNull { it.firstOrNull()?.uppercase() }.take(2).joinToString(""),
                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(colors.primary)
                    .clickable { FollowingRepository.unfollow(person.tmdbId) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = stringResource(Res.string.following_unfollow, person.name),
                    tint = colors.onPrimary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = person.name,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            color = colors.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        person.knownFor?.takeIf { it.isNotBlank() }?.let { department ->
            Text(
                text = department,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}
