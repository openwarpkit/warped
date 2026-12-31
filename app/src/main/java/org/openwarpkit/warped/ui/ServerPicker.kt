package org.openwarpkit.warped.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.openwarpkit.warped.R
import org.openwarpkit.warped.WarpedApplication
import org.openwarpkit.warped.engine.entryEngine
import org.openwarpkit.warped.model.Phase
import org.openwarpkit.warped.model.PingTarget
import org.openwarpkit.warped.model.WarpedState
import org.openwarpkit.warped.storage.WarpData
import org.openwarpkit.warped.subscription.SecondProbe
import org.openwarpkit.warped.subscription.Subscription
import org.openwarpkit.warped.subscription.SubscriptionError
import org.openwarpkit.warped.subscription.SubscriptionException
import org.openwarpkit.warped.subscription.SubscriptionServer
import org.openwarpkit.warped.subscription.XRAY_PROBE_BATCH_SIZE
import org.openwarpkit.warped.subscription.XrayHandshakeHelper
import org.openwarpkit.warped.vpn.EntryChain
import org.openwarpkit.warped.vpn.EntryError
import org.openwarpkit.warped.vpn.EntryException
import org.openwarpkit.warped.vpn.EntryPlan
import org.openwarpkit.warped.vpn.messageId
import org.openwarpkit.warped.vpn.subscriptionEntryPlan
import org.openwarpkit.warped.warped

internal data class ServerRevision(
    val updatedAt: Long,
    val entryId: String?,
    val route: String?,
    val testUrl: String,
) {
    override fun toString() = "ServerRevision"
}

internal fun Subscription.revision(
    plan: EntryPlan,
    testUrl: String = PingTarget.GOOGLE,
): ServerRevision {
    if (!plan.required) return ServerRevision(updatedAt, entryProfileId, null, testUrl)
    val digest = MessageDigest.getInstance("SHA-256")
    fun include(value: String?) {
        digest.update(value.orEmpty().encodeToByteArray())
        digest.update(0)
    }
    include(plan.error?.name)
    include(plan.temporaryId)
    plan.nodes.values.forEach { node ->
        include(Json.encodeToString(node.profile))
        include(node.server?.id)
        include(node.temporaryId)
    }
    return ServerRevision(updatedAt, entryProfileId, digest.digest().toHexString(), testUrl)
}

internal class ServerCheck(
    val app: WarpedApplication,
    val source: Subscription,
    val plan: EntryPlan,
    testUrl: String,
) {
    val target = requireNotNull(PingTarget.parse(testUrl))
    val version = source.revision(plan, testUrl)

    fun ensureCurrent() {
        val current = app.repository.data.value ?: throw CancellationException()
        val saved = current.subscriptions.firstOrNull { it.id == source.id }
        if (
            saved == null ||
                current.settings.testUrl != version.testUrl ||
                saved.updatedAt != source.updatedAt ||
                saved.entryProfileId != source.entryProfileId ||
                current.subscriptionEntryPlan(saved) != plan ||
                app.status.value.phase in setOf(Phase.STARTING, Phase.RECONNECTING)
        )
            throw CancellationException()
    }
}

internal class ServerResults : ViewModel() {
    private val bySource = mutableMapOf<String, Pair<ServerRevision, MutableMap<String, Int?>>>()

    var sourceId by mutableStateOf<String?>(null)
        private set

    private var testOnOpen = false
    private var testingVersion: ServerRevision? = null
    private var task: Job? = null
    var pending by mutableStateOf(emptySet<String>())
        private set

    fun open(id: String, test: Boolean) {
        stop()
        sourceId = id
        testOnOpen = test
    }

    fun close() {
        stop()
        testOnOpen = false
        sourceId = null
    }

    fun onSource(request: ServerCheck, blocked: Boolean) {
        if (request.source.id != sourceId) return
        if (blocked || testingVersion != request.version) stop()
        if (testOnOpen && !blocked) {
            testOnOpen = false
            start(request, request.source.servers)
        }
    }

    fun stop() {
        task?.cancel()
        task = null
        pending = emptySet()
        testingVersion = null
    }

    fun start(request: ServerCheck, servers: List<SubscriptionServer>) {
        val source = request.source
        if (task != null || servers.isEmpty() || sourceId != source.id) return
        val results = forSource(source, request.version)
        servers.forEach { results.remove(it.id) }
        pending = servers.mapTo(mutableSetOf()) { it.id }
        testingVersion = request.version
        val helper = XrayHandshakeHelper()
        val app = request.app
        val job =
            viewModelScope.launch(start = CoroutineStart.LAZY) {
                val second = SecondProbe(app)
                try {
                    request.ensureCurrent()
                    val chain =
                        EntryChain(
                            request.plan,
                            File(app.noBackupFilesDir, "identities"),
                            app.applicationInfo.nativeLibraryDir,
                            { app.entryEngine(it) },
                        )
                    if (request.plan.required) app.log.add("ENTRY_START")
                    measureWithEntry(
                        servers,
                        chain,
                        { batch, port ->
                            request.ensureCurrent()
                            helper.measure(batch, port, request.target)
                        },
                        secondary = { batch, port ->
                            request.ensureCurrent()
                            second.measure(batch, port, request.target)
                        },
                    ) { batch, values ->
                        request.ensureCurrent()
                        batch.forEachIndexed { i, node -> results[node.id] = values[i] }
                        pending = pending - batch.map { it.id }.toSet()
                    }
                    if (request.plan.required) app.log.add("ENTRY_RELEASED")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: EntryException) {
                    currentCoroutineContext().ensureActive()
                    app.log.add("ENTRY_${e.reason.name}")
                    app.error.compareAndSet(
                        null,
                        e.reason.messageId(),
                    )
                } catch (_: Exception) {
                    currentCoroutineContext().ensureActive()
                    app.log.add("PROXY_FAILED")
                    app.error.compareAndSet(null, R.string.warped_proxy_failed)
                } finally {
                    second.close()
                    if (task === currentCoroutineContext()[Job]) {
                        pending = emptySet()
                        task = null
                        testingVersion = null
                    }
                }
            }
        task = job
        job.start()
    }

    fun forSource(
        source: Subscription,
        revision: ServerRevision = source.revision(EntryPlan()),
    ): MutableMap<String, Int?> {
        bySource[source.id]
            ?.takeIf { it.first == revision }
            ?.let {
                return it.second
            }
        val results = mutableStateMapOf<String, Int?>()
        bySource[source.id] = revision to results
        return results
    }
}

internal suspend fun measureWithEntry(
    servers: List<SubscriptionServer>,
    chain: EntryChain,
    measure: suspend (List<SubscriptionServer>, Int?) -> List<Int?>,
    secondary: (suspend (List<SubscriptionServer>, Int?) -> List<Int?>?)? = null,
    publish: (List<SubscriptionServer>, List<Int?>) -> Unit,
) {
    val poll = Mutex()
    suspend fun checkEntry() = poll.withLock { chain.checkAlive() }
    suspend fun <T> checked(probe: suspend (Int?) -> T): T =
        withContext(Dispatchers.IO) {
            checkEntry()
            val values = probe(chain.handshakePort)
            checkEntry()
            values
        }
    try {
        chain.start()
        testServers(
            servers,
            { batch ->
                checked { port ->
                    try {
                        measure(batch, port)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (port == null || e is EntryException) throw e
                        checkEntry()
                        if (
                            e is SubscriptionException &&
                                e.reason == SubscriptionError.ALREADY_RUNNING
                        )
                            throw EntryException(EntryError.UNAVAILABLE)
                        throw EntryException(EntryError.FAILED)
                    }
                }
            },
            secondary?.let { probe -> { batch -> checked { port -> probe(batch, port) } } },
            publish,
        )
    } finally {
        chain.stop()
    }
}

private class ProbeBatch(
    val servers: List<SubscriptionServer>,
    val values: List<Int?>?,
    val secondary: Boolean,
)

internal suspend fun testServers(
    servers: List<SubscriptionServer>,
    measure: suspend (List<SubscriptionServer>) -> List<Int?>,
    secondary: (suspend (List<SubscriptionServer>) -> List<Int?>?)? = null,
    publish: (List<SubscriptionServer>, List<Int?>) -> Unit,
) = coroutineScope {
    val queue = ArrayDeque(servers.chunked(XRAY_PROBE_BATCH_SIZE))
    var primary: Deferred<ProbeBatch>? = null
    var extra: Deferred<ProbeBatch>? = null
    var parallel = secondary

    fun startBatch(
        probe: suspend (List<SubscriptionServer>) -> List<Int?>?,
        additional: Boolean,
    ): Deferred<ProbeBatch> {
        val batch = queue.removeFirst()
        return async {
            val values =
                try {
                    probe(batch)?.also { check(it.size == batch.size) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: EntryException) {
                    throw e
                } catch (e: Exception) {
                    if (
                        additional ||
                            (e is SubscriptionException &&
                                e.reason == SubscriptionError.ALREADY_RUNNING)
                    )
                        null
                    else List(batch.size) { null }
                }
            ProbeBatch(batch, values, additional)
        }
    }

    while (queue.isNotEmpty() || primary != null || extra != null) {
        currentCoroutineContext().ensureActive()
        if (primary == null && queue.isNotEmpty()) primary = startBatch(measure, false)
        if (extra == null && queue.isNotEmpty()) parallel?.let { extra = startBatch(it, true) }
        val done =
            select<ProbeBatch> {
                primary?.onAwait {
                    primary = null
                    it
                }
                extra?.onAwait {
                    extra = null
                    it
                }
            }
        currentCoroutineContext().ensureActive()
        if (done.values != null) {
            publish(done.servers, done.values)
        } else if (done.secondary) {
            parallel = null
            queue.addFirst(done.servers)
        } else {
            extra?.cancel()
            break
        }
    }
}

internal fun List<SubscriptionServer>.ranked(favorites: Set<String>, delays: Map<String, Int?>) =
    sortedWith(
        compareBy<SubscriptionServer>(
            { it.id !in favorites },
            { delays[it.id] ?: if (it.id in delays) Int.MAX_VALUE else Int.MAX_VALUE - 1 },
        ),
    )

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FavoriteButton(selected: Boolean, enabled: Boolean, toggle: () -> Unit) {
    val label =
        stringResource(if (selected) R.string.warped_unfavorite else R.string.warped_favorite)
    TooltipBox(
        positionProvider =
            TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
    ) {
        IconButton(onClick = toggle, enabled = enabled) {
            Icon(
                if (selected) Icons.Filled.Star else Icons.Outlined.StarBorder,
                contentDescription = label,
                tint =
                    if (selected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun ServerPicker(
    source: Subscription,
    selectedId: String?,
    state: WarpedState,
    results: ServerResults,
    choosing: Boolean,
    onFavorite: (String) -> Unit,
    onSelect: (SubscriptionServer) -> Unit,
) {
    val app = LocalContext.current.warped
    val plan =
        remember(source, state.profiles, state.subscriptions, state.settings.psiphonEntries) {
            WarpData(state.profiles, state.subscriptions, state.settings)
                .subscriptionEntryPlan(source)
        }
    val request =
        remember(app, source, plan, state.settings.testUrl) {
            ServerCheck(app, source, plan, state.settings.testUrl)
        }
    val delays = remember(source.id, request.version) { results.forSource(source, request.version) }
    var search by rememberSaveable(source.id) { mutableStateOf("") }
    val query = search.trim()
    val filtered =
        remember(query, source.servers) {
            if (query.isEmpty()) source.servers
            else
                source.servers.filter {
                    it.publicName().contains(query, ignoreCase = true) ||
                        it.protocol.contains(query, ignoreCase = true)
                }
        }
    val visible = filtered.ranked(source.favorites, delays)
    val blocked = state.phase == Phase.STARTING || state.phase == Phase.RECONNECTING || state.busy
    val running = results.pending.isNotEmpty()
    LaunchedEffect(source.id, request.version, blocked) { results.onSource(request, blocked) }
    BackHandler(onBack = results::close)
    BoxWithConstraints(Modifier.fillMaxSize().testTag("server-page")) {
        val compact = maxWidth < 360.dp * LocalDensity.current.fontScale
        Column(Modifier.fillMaxSize()) {
            Header(R.string.warped_server, onBack = results::close) {
                val label =
                    stringResource(
                        if (running) R.string.warped_stop_testing else R.string.warped_test_servers,
                    )
                val icon = if (running) Icons.Outlined.Stop else Icons.Outlined.Speed
                val enabled = running || (!blocked && visible.isNotEmpty())
                val check = {
                    if (running) results.stop() else results.start(request, visible)
                }
                if (compact) {
                    IconButton(onClick = check, enabled = enabled) { Icon(icon, label) }
                } else {
                    TextButton(onClick = check, enabled = enabled) {
                        Icon(icon, null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(label)
                    }
                }
            }
            if (source.servers.size > 8 || search.isNotEmpty()) {
                SearchField(search, Modifier.padding(horizontal = 20.dp).testTag("server-search")) {
                    search = it
                }
            }
            Box(Modifier.fillMaxWidth().height(3.dp)) {
                if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            key(source.id, query) {
                val initial = remember {
                    if (query.isBlank() && source.favorites.isEmpty())
                        (visible.indexOfFirst { it.id == selectedId } - 2).coerceAtLeast(0)
                    else 0
                }
                val scroll = rememberLazyListState(initialFirstVisibleItemIndex = initial)
                LazyColumn(
                    state = scroll,
                    modifier =
                        Modifier.fillMaxWidth()
                            .weight(1f)
                            .imePadding()
                            .selectableGroup()
                            .testTag("server-list"),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    items(visible) { node ->
                        val latency = delays[node.id]
                        val checking = node.id in results.pending
                        val status =
                            when {
                                checking -> stringResource(R.string.warped_testing)
                                latency != null -> stringResource(R.string.warped_delay, latency)
                                delays.containsKey(node.id) ->
                                    stringResource(R.string.warped_no_response)
                                else -> null
                            }
                        val colors = MaterialTheme.colorScheme
                        val statusColor =
                            when {
                                checking -> colors.onSurfaceVariant
                                latency != null -> colors.tertiary
                                else -> colors.error
                            }
                        val selected = node.id == selectedId
                        Row(
                            Modifier.fillMaxWidth()
                                .background(
                                    if (selected) colors.primary.copy(alpha = 0.08f)
                                    else colors.surface,
                                )
                                .padding(end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                Modifier.weight(1f)
                                    .then(
                                        if (!choosing) Modifier
                                        else
                                            Modifier.selectable(
                                                selected,
                                                enabled = !state.busy,
                                                role = Role.RadioButton,
                                                onClick = { onSelect(node) },
                                            ),
                                    )
                                    .heightIn(min = 68.dp)
                                    .padding(
                                        start = 20.dp,
                                        end = 12.dp,
                                        top = 10.dp,
                                        bottom = 10.dp,
                                    ),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                if (choosing) RadioButton(selected = selected, onClick = null)
                                Column(
                                    Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Text(
                                        node.publicName(),
                                        color = colors.onSurface,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                        style =
                                            if (selected) MaterialTheme.typography.titleMedium
                                            else MaterialTheme.typography.bodyLarge,
                                    )
                                    Text(
                                        node.protocol.uppercase(),
                                        color = colors.onSurfaceVariant,
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                    if (compact && status != null)
                                        Text(
                                            status,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = statusColor,
                                        )
                                }
                                if (!compact && status != null) {
                                    Text(
                                        status,
                                        modifier = Modifier.widthIn(max = 104.dp),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = statusColor,
                                    )
                                }
                            }
                            key(node.id) {
                                FavoriteButton(node.id in source.favorites, !state.busy) {
                                    onFavorite(node.id)
                                }
                            }
                            IconButton(
                                onClick = { results.start(request, listOf(node)) },
                                enabled = !blocked && !running,
                            ) {
                                Icon(
                                    Icons.Outlined.Speed,
                                    stringResource(R.string.warped_test_server),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
