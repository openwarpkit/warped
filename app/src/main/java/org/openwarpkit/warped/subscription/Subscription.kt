package org.openwarpkit.warped.subscription

import java.util.UUID
import kotlinx.serialization.Serializable

@Serializable
data class SubscriptionServer(
    val id: String,
    val name: String,
    val protocol: String,
    val link: String,
) {
    override fun toString(): String = "SubscriptionServer(protocol=$protocol)"
}

@Serializable
data class Subscription(
    val url: String?,
    val servers: List<SubscriptionServer>,
    val selectedId: String?,
    val updatedAt: Long,
    val id: String = UUID.randomUUID().toString(),
    val entryProfileId: String? = null,
    val favorites: Set<String> = emptySet(),
    val preset: Boolean = false,
) {
    val selected: SubscriptionServer?
        get() = servers.firstOrNull { it.id == selectedId }

    fun toggleFavorite(id: String): Subscription {
        require(servers.any { it.id == id })
        return copy(favorites = if (id in favorites) favorites - id else favorites + id)
    }

    fun select(id: String): Subscription {
        if (servers.none { it.id == id })
            throw SubscriptionException(SubscriptionError.MISSING_SERVER)
        return copy(selectedId = id)
    }

    override fun toString(): String = "Subscription(servers=${servers.size})"
}

enum class SubscriptionError {
    INVALID_SOURCE,
    DOWNLOAD_FAILED,
    TOO_LARGE,
    NO_SERVERS,
    MISSING_SERVER,
    UNSUPPORTED_SERVER,
    ALREADY_RUNNING,
    ENGINE_UNAVAILABLE,
    ENGINE_FAILED,
}

class SubscriptionException(val reason: SubscriptionError) : Exception(reason.name)
