package org.openwarpkit.warped.model

import kotlinx.serialization.Serializable

@Serializable
data class ProxyCredentials(val username: String, val password: String) {
    init {
        require(':' !in username)
        require(
            listOf(username, password).all {
                it.isNotBlank() && it.none(Char::isISOControl) && it.encodeToByteArray().size <= 255
            },
        )
    }

    override fun toString() = "ProxyCredentials"
}

data class LocalProxy(
    val socksPort: Int?,
    val httpPort: Int? = null,
    val allowSocks4: Boolean = false,
    val credentials: ProxyCredentials? = null,
) {
    init {
        require(socksPort != null || httpPort != null)
        require(socksPort == null || socksPort in WarpSettings.PROXY_PORTS)
        require(httpPort == null || httpPort in WarpSettings.PROXY_PORTS)
        require(socksPort != httpPort)
        require(!allowSocks4 || (socksPort != null && credentials == null))
    }

    val primaryPort: Int
        get() = socksPort ?: checkNotNull(httpPort)

    val secondaryPort: Int?
        get() = httpPort.takeIf { socksPort != null }
}
