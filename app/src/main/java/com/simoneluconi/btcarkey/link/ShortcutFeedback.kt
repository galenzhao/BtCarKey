package com.simoneluconi.btcarkey.link

/**
 * The latest shortcut sentence (connecting, locked, not connected), shown on the tiles and the
 * widget. In memory only: it is news about the command just asked for, not something to keep.
 */
internal object ShortcutFeedback {
    var text: String? = null
        private set

    fun show(text: String) {
        this.text = text
    }

    fun clear() {
        text = null
    }
}
