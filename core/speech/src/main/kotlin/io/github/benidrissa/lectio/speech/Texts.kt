package io.github.benidrissa.lectio.speech

import android.content.Context
import androidx.annotation.StringRes

/** The French texts of this module (resources), behind a seam so that logic tests need no Android. */
internal interface Texts {
    fun get(@StringRes id: Int, vararg args: Any): String
}

internal class ContextTexts(private val context: Context) : Texts {
    override fun get(id: Int, vararg args: Any): String = context.getString(id, *args)
}
