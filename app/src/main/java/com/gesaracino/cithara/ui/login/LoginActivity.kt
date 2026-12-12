package com.gesaracino.cithara.ui.login

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.activity.enableEdgeToEdge
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.databinding.ActivityLoginBinding
import com.gesaracino.cithara.R
import com.gesaracino.cithara.helper.ThemeHelper
import com.gesaracino.cithara.ui.activity.MainActivity

private const val PERMISSIONS_IDX: Int = 1
private const val BACKUPS_IDX: Int = 2
private const val THEMES_IDX: Int = 3
private const val SERVERS_IDX: Int = 4

/**
 * Opens one page on its own: permissions, backups, themes or the server form, chosen by the
 * [EXTRA_SELECT_FRAGMENT] extra. Started without a page, which is what an old home-screen shortcut
 * or another app does, it opens the app and closes.
 */
class LoginActivity : AppCompatActivity() {
    private lateinit var binding: ActivityLoginBinding
    private var hideTopAppBar: Boolean = true
    private var selectedFragment: Int = NO_PAGE
    private var serverMode: String = SERVER_MODE_ADD
    private var serverId: String? = null
    private var forResult: Boolean = false
    private var focusPassword: Boolean = false
    private var redirectOrigin: String? = null

    @OptIn(UnstableApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeHelper.enableThemeSwitch(this)
        super.onCreate(savedInstanceState)

        if (!hasPage(intent)) {
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }

        enableEdgeToEdge()

        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)

        initIntentHandler()
        initEdgeToEdge()
        initTopAppBarLayout()
        if (savedInstanceState == null) showPage()
    }

    private fun initIntentHandler() {
        hideTopAppBar    = intent.getBooleanExtra("HIDE_TOPAPPBAR_LAYOUT", true)

        selectedFragment = intent.getIntExtra(EXTRA_SELECT_FRAGMENT, NO_PAGE)

        // Only the server form reads these: which server it edits or copies, and whether the
        // server list is waiting for the one it saves.
        serverMode = intent.getStringExtra(EXTRA_SERVER_MODE) ?: SERVER_MODE_ADD
        serverId = intent.getStringExtra(EXTRA_SERVER_ID)
        forResult = intent.getBooleanExtra(EXTRA_FOR_RESULT, false)
        focusPassword = intent.getBooleanExtra(EXTRA_FOCUS_PASSWORD, false)
        redirectOrigin = intent.getStringExtra(EXTRA_REDIRECT_ORIGIN)
    }

    private fun initEdgeToEdge() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.main) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            // The keyboard too, so the buttons at the bottom of a page stay in view while typing.
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, maxOf(systemBars.bottom, keyboard.bottom))
            insets
        }
    }

    private fun initTopAppBarLayout() {
        if (hideTopAppBar) {
            binding.topAppBar.visibility = View.GONE
            return
        }
        binding.topAppBar.setOnClickListener { finish() }
        binding.topAppBar.title = getString(
            when (selectedFragment) {
                PERMISSIONS_FRAGMENT -> R.string.la_appbar_permission_title
                BACKUPS_FRAGMENT -> R.string.la_appbar_backup_title
                THEMES_FRAGMENT -> R.string.la_appbar_themes_title
                else -> R.string.la_appbar_server_title
            }
        )
    }

    @OptIn(UnstableApi::class)
    private fun showPage() {
        val page: Fragment = when (selectedFragment) {
            PERMISSIONS_FRAGMENT -> LoginPermissionFragment.newInstance(singlePageMode = true)
            BACKUPS_FRAGMENT -> LoginBackupFragment.newInstance(singlePageMode = true)
            THEMES_FRAGMENT -> LoginThemeFragment.newInstance(singlePageMode = true)
            else -> LoginServerFragment.newInstance(
                singlePageMode = true,
                mode = serverMode,
                serverId = serverId,
                forResult = forResult,
                focusPassword = focusPassword,
                redirectOrigin = redirectOrigin
            )
        }
        supportFragmentManager.beginTransaction()
            .replace(R.id.pageContainer, page)
            .commit()
    }

    companion object {
        const val PERMISSIONS_FRAGMENT: Int = PERMISSIONS_IDX
        const val BACKUPS_FRAGMENT: Int = BACKUPS_IDX
        const val THEMES_FRAGMENT: Int = THEMES_IDX
        const val SERVERS_FRAGMENT: Int = SERVERS_IDX

        private const val NO_PAGE: Int = -1

        /** Int extra: the page to open, one of the `_FRAGMENT` values. Without it the app opens instead. */
        const val EXTRA_SELECT_FRAGMENT: String = "SELECT_FRAGMENT"

        /** String extra: how the server form opens, one of the `SERVER_MODE_` values. Add when missing. */
        const val EXTRA_SERVER_MODE: String = "SERVER_MODE"
        /** String extra: the id of the server to edit or to copy. */
        const val EXTRA_SERVER_ID: String = "SERVER_ID"
        /** Boolean extra: the caller waits for the saved server, see [RESULT_SERVER_ID]. */
        const val EXTRA_FOR_RESULT: String = "SERVER_FOR_RESULT"

        /** Boolean extra: the server form opens with the cursor in the password field, for a server that has none. */
        const val EXTRA_FOCUS_PASSWORD: String = "SERVER_FOCUS_PASSWORD"

        /**
         * String extra: `scheme://host` a write was redirected to. The edit that comes from the redirect sheet
         * opens with the address on it and keeps the unsent changes when saved there. Only for this edit.
         */
        const val EXTRA_REDIRECT_ORIGIN: String = "SERVER_REDIRECT_ORIGIN"

        const val SERVER_MODE_ADD: String = "add"
        const val SERVER_MODE_EDIT: String = "edit"
        const val SERVER_MODE_DUPLICATE: String = "duplicate"

        /**
         * String: the id of the server the form saved. Only the id travels, never the `Server` with its password:
         * the caller looks the row up itself.
         */
        const val RESULT_SERVER_ID: String = "SAVED_SERVER_ID"
        /** Boolean: the user chose "Save and sign in". */
        const val RESULT_SIGN_IN: String = "SIGN_IN"

        /** The answer of the server form to a caller that waits for it: the saved server's id and the sign-in choice. */
        @JvmStatic
        fun serverResult(serverId: String, signIn: Boolean): Intent =
            Intent().putExtra(RESULT_SERVER_ID, serverId).putExtra(RESULT_SIGN_IN, signIn)

        /** Whether [intent] names a page this activity can open. */
        @JvmStatic
        fun hasPage(intent: Intent?): Boolean = when (intent?.getIntExtra(EXTRA_SELECT_FRAGMENT, NO_PAGE)) {
            PERMISSIONS_FRAGMENT, BACKUPS_FRAGMENT, THEMES_FRAGMENT, SERVERS_FRAGMENT -> true
            else -> false
        }
    }
}
