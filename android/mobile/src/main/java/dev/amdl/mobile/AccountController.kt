package dev.amdl.mobile

internal interface AccountController {
    val checked: Boolean
    val signingOut: Boolean
    val disconnected: Boolean get() = false
    val authorizationDenied: Boolean get() = false
    val supported: Boolean
    val canLogin: Boolean
    val canRestore: Boolean
    val missingAuthorization: String?
    val signedIn: Boolean
    val loadingRegion: Boolean
    val regionFailed: Boolean
    val canClear: Boolean
    val busy: Boolean
    val fetching: Boolean
    val prompt: Prompt?
    val error: String?
    val membership: Membership
    val region: String?
    val shelf: CloudShelf
    val playlist: CloudPlaylist?
    val playlists: List<CloudPlaylist>
    val songs: List<CloudSong>

    fun open()
    fun login()
    fun restore()
    fun logout()
    fun cancel()
    fun timeout()
    fun leave()
    fun respond(button: Long, fields: Map<Long, String>)
    fun showRegion()
    fun browse(target: CloudShelf, selected: CloudPlaylist? = null)
}
