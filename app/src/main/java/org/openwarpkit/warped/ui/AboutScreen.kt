package org.openwarpkit.warped.ui

import android.content.ActivityNotFoundException
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.openwarpkit.warped.BuildConfig
import org.openwarpkit.warped.ProjectLinks
import org.openwarpkit.warped.R

private fun openProjectLink(handler: UriHandler, url: String, onFailure: () -> Unit) {
    try {
        handler.openUri(url)
    } catch (_: IllegalArgumentException) {
        onFailure()
    } catch (_: SecurityException) {
        onFailure()
    } catch (_: ActivityNotFoundException) {
        onFailure()
    }
}

private class AboutLink(
    @StringRes val label: Int,
    val icon: ImageVector,
    val url: String,
    @StringRes val detail: Int? = null,
)

private fun projectLinks(github: ImageVector) =
    listOf(
        AboutLink(
            R.string.warped_author,
            Icons.Outlined.PersonOutline,
            ProjectLinks.AUTHOR,
            R.string.warped_author_name,
        ),
        AboutLink(
            R.string.warped_support_project,
            Icons.Outlined.FavoriteBorder,
            ProjectLinks.SUPPORT,
            R.string.warped_support_service,
        ),
        AboutLink(
            R.string.warped_source_code,
            github,
            ProjectLinks.SOURCE,
            R.string.warped_source_service,
        ),
        AboutLink(R.string.warped_licenses, Icons.Outlined.Description, ProjectLinks.LICENSES),
        AboutLink(
            R.string.warped_check_updates,
            Icons.Outlined.SystemUpdate,
            ProjectLinks.RELEASES,
        ),
    )

private fun communityLinks(telegram: ImageVector) =
    listOf(
        AboutLink(
            R.string.warped_author_channel,
            telegram,
            ProjectLinks.CHANNEL,
        ),
        AboutLink(
            R.string.warped_warp_channel,
            telegram,
            ProjectLinks.WARP_CHANNEL,
        ),
        AboutLink(
            R.string.warped_telegram_chat,
            Icons.Outlined.ChatBubbleOutline,
            ProjectLinks.CHAT,
        ),
        AboutLink(R.string.warped_forum, Icons.Outlined.Forum, ProjectLinks.FORUM),
        AboutLink(R.string.warped_report_issue, Icons.Outlined.BugReport, ProjectLinks.ISSUES),
    )

@Composable
internal fun ColumnScope.AboutScreen(snackbar: SnackbarHostState) {
    val github = ImageVector.vectorResource(R.drawable.ic_github_outline)
    val telegram = ImageVector.vectorResource(R.drawable.ic_telegram_outline)
    val projects = remember(github) { projectLinks(github) }
    val community = remember(telegram) { communityLinks(telegram) }
    val handler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val error = stringResource(R.string.warped_open_link_failed)
    val open: (String) -> Unit = { url ->
        openProjectLink(handler, url) {
            if (snackbar.currentSnackbarData?.visuals?.message != error) {
                scope.launch { snackbar.showSnackbar(error) }
            }
        }
    }
    Header(R.string.warped_about)
    Column(
        Modifier.fillMaxWidth()
            .weight(1f)
            .verticalScroll(rememberScrollState())
            .padding(bottom = 20.dp),
    ) {
        AboutHeader(
            stringResource(
                R.string.warped_about_version,
                BuildConfig.VERSION_NAME,
                BuildConfig.VERSION_CODE,
            ),
        )
        AboutGroup(R.string.warped_project, projects, open)
        AboutGroup(R.string.warped_community, community, open)
    }
}

@Composable
private fun AboutHeader(version: String) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Image(
            painter = painterResource(R.drawable.warped_logo),
            contentDescription = null,
            modifier = Modifier.size(80.dp),
        )
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.app_name),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            version,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun AboutGroup(@StringRes title: Int, links: List<AboutLink>, open: (String) -> Unit) {
    Section(title)
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
    ) {
        Column {
            links.forEachIndexed { index, link ->
                if (index > 0) {
                    HorizontalDivider(
                        modifier = Modifier.padding(start = 60.dp, end = 20.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                    )
                }
                RowContent(
                    title = stringResource(link.label),
                    subtitle = link.detail?.let { stringResource(it) },
                    icon = link.icon,
                    modifier = Modifier.clickable(role = Role.Button) { open(link.url) },
                ) {
                    Icon(
                        Icons.AutoMirrored.Outlined.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
