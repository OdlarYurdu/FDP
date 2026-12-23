package az.odlaryurdu.fdp.ui

import android.inputmethodservice.InputMethodService

/** Shows nothing and writes nothing. */
class SilentKeyboard : InputMethodService() {
    override fun onEvaluateInputViewShown() = false
}
