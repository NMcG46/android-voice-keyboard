// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.typed

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.AudioAndHapticFeedbackManager
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.databinding.ClipboardSuggestionBinding
import helium314.keyboard.latin.utils.ToolbarKey

object LastTypedViews {
    /** The button above the keys that puts [lost] back. It looks like the one for a fresh clip. */
    fun chip(ims: LatinIME, lost: String, parent: ViewGroup): View =
        chip(ims, parent, ims.getString(R.string.last_typed_bring_back, lost.trim().take(200).replace('\n', ' ')),
            { ims.lastTyped?.bringBack(lost) }, { ims.lastTyped?.dismissOffer() })

    /** The button above the keys that puts the text from before a translation back. */
    fun undoTranslation(ims: LatinIME, parent: ViewGroup): View =
        chip(ims, parent, ims.getString(R.string.translate_undo), {
            ims.removeExternalSuggestions()
            ims.inputLogic.undoTranslation()
        }, {
            ims.inputLogic.forgetTranslation()
            ims.removeExternalSuggestions()
        })

    private fun chip(ims: LatinIME, parent: ViewGroup, label: String, onUse: () -> Unit, onClose: () -> Unit): View {
        val binding = ClipboardSuggestionBinding.inflate(LayoutInflater.from(ims), parent, false)
        val colors = ims.mSettings.current.mColors
        fun View.onTap(action: () -> Unit) = setOnClickListener {
            AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, it, HapticEvent.KEY_PRESS)
            action()
        }
        binding.clipboardSuggestionText.apply {
            ims.mSettings.getCustomTypeface()?.let { typeface = it }
            text = label
            setTextColor(colors.get(ColorType.KEY_TEXT))
            onTap(onUse)
        }
        binding.clipboardSuggestionClose.apply {
            setImageDrawable(ims.mKeyboardSwitcher.keyboard?.mIconsSet?.getIconDrawable(ToolbarKey.CLOSE_HISTORY.name.lowercase()))
            contentDescription = ims.getString(R.string.last_typed_dismiss)
            colors.setColor(this, ColorType.REMOVE_SUGGESTION_ICON)
            onTap(onClose)
        }
        return binding.root
    }
}
