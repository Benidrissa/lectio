package io.github.benidrissa.lectio.feature.reader

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri

/** Opens a link of the text with the system (the browser for a web address). Returns false when nothing could open it. */
internal fun openLink(context: Context, href: String): Boolean {
    if (!isOpenableLink(href)) return false
    return try {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(href.trim()))
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: SecurityException) {
        false
    }
}
