package com.gesaracino.cithara.ui.server

import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.util.CustomHeaders

/** What the user typed or chose in the server form. */
data class ServerFormInput(
    val address: String = "",
    val username: String = "",
    val password: String = "",
    /** Empty uses the address. */
    val name: String = "",
    /** The "Legacy sign-in" switch: the password is sent as it is (`Server.isLowSecurity`). */
    val legacySignIn: Boolean = false,
    /** The alias of the client certificate, empty for none. */
    val clientCert: String = "",
    /** The raw text of the custom headers, empty for none. */
    val customHeaders: String = "",
) {
    companion object {
        /** The form filled from a saved server. */
        @JvmStatic
        fun from(server: Server) = ServerFormInput(
            address = server.address,
            username = server.username,
            password = server.password,
            name = server.serverName,
            legacySignIn = server.isLowSecurity,
            clientCert = server.clientCert.orEmpty(),
            customHeaders = server.customHeaders.orEmpty(),
        )
    }
}

/** What is wrong with a [ServerFormInput]. A field that is fine is null or false. */
data class ServerFormErrors(
    val address: AddressError? = null,
    val username: Boolean = false,
    val password: Boolean = false,
    /** The first line of the custom headers that is not `Name: Value`, counting from 1. */
    val invalidHeaderLine: Int? = null,
) {
    enum class AddressError { REQUIRED, INVALID }

    val isEmpty: Boolean
        get() = address == null && !username && !password && invalidHeaderLine == null
}

/** The rules of the server form, with no view in them. */
object ServerForm {
    /** The checks the editor always made, in its fields. The name is optional now. */
    @JvmStatic
    fun validate(input: ServerFormInput): ServerFormErrors = ServerFormErrors(
        address = addressError(input.address),
        username = input.username.isEmpty(),
        password = input.password.isEmpty(),
        invalidHeaderLine = CustomHeaders.invalidLineNumbers(input.customHeaders).firstOrNull(),
    )

    private fun addressError(typed: String): ServerFormErrors.AddressError? = when {
        typed.isEmpty() -> ServerFormErrors.AddressError.REQUIRED
        !ServerAddress.isValid(typed) -> ServerFormErrors.AddressError.INVALID
        else -> null
    }

    /**
     * The row to save. [id] is the key of the row: a new one from `ServerIds.newId()` for an added
     * or duplicated server, the saved one when editing. The values are stored the way the editor
     * always stored them: an absent certificate is an empty string, absent headers are null.
     */
    @JvmStatic
    fun toServer(input: ServerFormInput, id: String, timestamp: Long): Server = Server(
        serverId = id,
        serverName = input.name.trim().ifEmpty { ServerAddress.defaultName(input.address) },
        username = input.username,
        password = input.password,
        address = ServerAddress.normalize(input.address),
        timestamp = timestamp,
        isLowSecurity = input.legacySignIn,
        clientCert = input.clientCert,
        customHeaders = input.customHeaders.trim().ifEmpty { null },
    )

    /** The form of a copy of [source]: the same fields, and the name "Copy of <name>". */
    @JvmStatic
    fun duplicate(source: Server, copyName: (String) -> String): ServerFormInput =
        ServerFormInput.from(source).copy(name = copyName(source.serverName))

    /** The options of the "Advanced options" section that [input] uses, in the order the section lists them. */
    @JvmStatic
    fun advancedOptionsInUse(input: ServerFormInput): List<AdvancedOption> = buildList {
        if (input.clientCert.isNotEmpty()) add(AdvancedOption.CLIENT_CERTIFICATE)
        if (input.customHeaders.isNotBlank()) add(AdvancedOption.CUSTOM_HEADERS)
        if (input.legacySignIn) add(AdvancedOption.LEGACY_SIGN_IN)
    }

    enum class AdvancedOption { CLIENT_CERTIFICATE, CUSTOM_HEADERS, LEGACY_SIGN_IN }

    /** How many headers [raw] sets. */
    @JvmStatic
    fun headerCount(raw: String?): Int = CustomHeaders.parse(raw).size
}
