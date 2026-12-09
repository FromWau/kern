package com.fromwau.kern.permissions

/** What the user answered your app's prompt for a [Permission] on the desktop. */
public enum class Consent {
    /** Allow this once: the request is granted, nothing is remembered, and the next request asks again. */
    Once,

    /** Allow from now on: remembered, and every later request is granted without asking. */
    Always,

    /**
     * Deny from now on: remembered, and every later request answers [NotGranted.OnlyInSettings] without asking, until
     * your app calls the desktop `SystemPermissions.forget`.
     */
    Deny,
}
