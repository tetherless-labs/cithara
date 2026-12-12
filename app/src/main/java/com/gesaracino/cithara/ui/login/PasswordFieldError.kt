package com.gesaracino.cithara.ui.login

import com.gesaracino.cithara.ui.server.ServerStatus

/**
 * What the password field of the server form says about the last test. The error "Wrong username or password" belongs to
 * one test of one address and user: a later test or an edit of the address or the user name makes it stale (RT-02).
 * Pure, so the rule is tested without the fragment.
 */
object PasswordFieldError {
    /**
     * The error of the password field when a test has finished with [status]: [wrongCredentials] for a refused sign-in,
     * else none. It replaces whatever the field showed, so the error of an earlier test never survives a later one.
     * (The password is never "required" by a test: a test of an empty password is not sent.)
     */
    @JvmStatic
    fun afterTest(status: ServerStatus, wrongCredentials: String): String? =
        if (status is ServerStatus.WrongCredentials) wrongCredentials else null

    /**
     * The error after the address or the user name was edited: the test's [wrongCredentials] is dropped, any other error
     * of the field (an empty password) is kept.
     */
    @JvmStatic
    fun afterAddressOrUserEdit(current: CharSequence?, wrongCredentials: String): CharSequence? =
        if (current?.toString() == wrongCredentials) null else current
}
